import { afterAll, expect, test } from "bun:test";
import { rmSync, writeFileSync } from "node:fs";
import { judge } from "./speech";
const token = "test-token-test-token-test", port = 18788, usage = `${import.meta.dir}/usage.speech.json`, script = `${import.meta.dir}/speech.fake.js`;
// A stand-in for the model: ready after a moment, repeats what it was sent, and does as the sound says.
writeFileSync(script, `const at=Date.now();const port=+process.argv[process.argv.indexOf("--port")+1];let most=0,now=0;
Bun.serve({hostname:"127.0.0.1",port,async fetch(q){if(new URL(q.url).pathname==="/health")return new Response("",{status:Date.now()-at>300?200:503});
if(q.headers.get("authorization")!=="Bearer "+process.env.LLAMA_API_KEY)return new Response("",{status:401});
const b=await q.json();const u=b.messages.at(-1).content[0].input_audio;const a=Buffer.from(u.data,"base64").toString().trim();if(a==="die")process.exit(1);
most=Math.max(most,++now);await Bun.sleep(60);now--;
const text=a==="most"?""+most:a+"|"+(b.messages.length>1?b.messages[0].content:"")+"|"+(process.env.RELAY_TOKEN||process.env.DEEPSEEK_API_KEY?"a key":"none");
return Response.json({choices:[{message:{content:text,reasoning_content:"language Chinese"},logprobs:{content:[{token:"x",logprob:0}]}}]})}});`);
const p = Bun.spawn(["bun", `${import.meta.dir}/server.ts`], { cwd: import.meta.dir, stdout: "ignore", env: { ...process.env, RELAY_TOKEN: token, DEEPSEEK_API_KEY: "secret", HOST: "127.0.0.1", PORT: `${port}`, USAGE_FILE: usage, SPEECH_COMMAND: `${process.execPath}|${script}` } });
afterAll(() => { p.kill(); rmSync(usage, { force: true }); rmSync(script, { force: true }); });
const h = { authorization: `Bearer ${token}` }, base = `http://127.0.0.1:${port}`;
const pad = (s: string) => s.padEnd(8_000); // long enough to be sound
const hear = (b: string | Uint8Array, more = {}) => fetch(`${base}/hear`, { method: "POST", headers: { ...h, ...more }, body: b as any });
const state = async () => (await (await fetch(`${base}/health`, { headers: h })).json()).speech.state;
const power = (load: boolean) => fetch(`${base}/speech`, { method: "POST", headers: h, body: JSON.stringify({ load }) });

test("loads when needed, hears, unloads, and comes back", async () => {
  for (let i = 0; i < 50; i++) { try { await fetch(base); break; } catch { await Bun.sleep(100); } }
  expect((await fetch(`${base}/hear`, { method: "POST", body: "x" })).status).toBe(401);
  expect((await fetch(`${base}/speech`, { method: "POST", body: "{}" })).status).toBe(401);
  expect(await state()).toBe("off");
  const all = await Promise.all(["one", "two", "three"].map(async (x) => (await hear(pad(x), { "x-before": encodeURIComponent("你好") })).json()));
  expect(all.map((a) => a.text)).toEqual(["one|你好|none", "two|你好|none", "three|你好|none"]);
  expect(all[0]).toMatchObject({ language: "Chinese", sure: 1, odd: false });
  expect(await state()).toBe("ready");
  await Promise.all(Array.from({ length: 12 }, () => hear(pad("x"))));
  expect((await (await hear(pad("most"))).json()).text).toBe("4"); // never more at once than there are places
  expect((await hear("")).status).toBe(400);
  expect((await hear(new Uint8Array(700_000))).status).toBe(400);
  expect((await hear(pad("die"))).status).toBe(503);
  for (let i = 0; i < 20 && (await state()) !== "off"; i++) await Bun.sleep(50);
  expect(await state()).toBe("off");
  expect((await hear(pad("again"))).status).toBe(200);
  await power(false); expect(await state()).toBe("off");
  await power(true); expect(await state()).toBe("loading");
  expect((await hear(pad("while loading"))).status).toBe(200);
  await power(false); await power(true); await power(false); expect(await state()).toBe("off"); // called off while it loads
  await Bun.sleep(600); expect(await state()).toBe("off");
}, 20_000);

test("knows when something was made up", () => {
  const t = (s: string, p: number) => [...s].map((token) => ({ token, logprob: Math.log(p) }));
  const head = [{ token: "language", logprob: 0 }, { token: " Chinese", logprob: 0 }, { token: "<asr_text>", logprob: -9 }];
  expect(judge("三点集合。", "language Chinese", [...head, ...t("三点集合。", 0.99)], 3)).toEqual({ text: "三点集合。", language: "Chinese", sure: 0.99, odd: false, unsure: [] });
  expect(judge("三点", "", [...head, ...t("三", 0.5), ...t("点", 1)], 3)).toMatchObject({ sure: 0.75, unsure: ["三"] });
  expect(judge("跨区，".repeat(40), "", t("跨区", 0.95), 15).odd).toBe(true);
  expect(judge("我们下午三点半在这里集合，请大家不要迟到。", "", [], 5).odd).toBe(false);
  expect(judge("我们下午三点半在这里集合，请大家不要迟到。", "", [], 1).odd).toBe(true);
  expect(judge("", "", [], 5)).toMatchObject({ text: "", sure: 0, odd: false });
});
