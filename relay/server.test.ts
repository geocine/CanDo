import { afterAll, expect, test } from "bun:test";
import { rmSync } from "node:fs";
const token = "test-token-test-token-test";
const seen: any[] = [];
const up = Bun.serve({ port: 0, hostname: "127.0.0.1", async fetch(r) {
  seen.push({ path: new URL(r.url).pathname, key: r.headers.get("x-goog-api-key"), auth: r.headers.get("authorization"), body: await r.json() });
  if (r.url.includes("generateContent")) return Response.json({ candidates: [{ content: { parts: [{ text: "o" }, { text: "k" }] } }], usageMetadata: { promptTokenCount: 6, totalTokenCount: 10 } });
  return Response.json({ choices: [{ message: { content: "hi" } }], usage: { prompt_tokens: 60, completion_tokens: 40, total_tokens: 100 } });
} });
const usage = `${import.meta.dir}/usage.test.json`;
rmSync(usage, { force: true });
const port = 18787;
const p = Bun.spawn(["bun", `${import.meta.dir}/server.ts`], { cwd: import.meta.dir, stdout: "ignore", env: { ...process.env,
  RELAY_TOKEN: token, HOST: "127.0.0.1", PORT: `${port}`, DEEPSEEK_API_KEY: "k1", GEMINI_API_KEY: "g1", GEMINI_URL: `http://127.0.0.1:${up.port}/models`, DAILY_TOKEN_CAP: "150",
  DEEPSEEK_URL: `http://127.0.0.1:${up.port}/`, USAGE_FILE: usage } });
afterAll(() => { p.kill(); up.stop(true); rmSync(usage, { force: true }); });
const base = `http://127.0.0.1:${port}`;
const h = { authorization: `Bearer ${token}` };
const chat = (headers: any = h, body: any = { messages: [{ role: "user", content: "x" }], max_tokens: 99999, model: "expensive" }) =>
  fetch(`${base}/chat`, { method: "POST", headers, body: JSON.stringify(body) });

test("auth, forwarding, limits and cap", async () => {
  for (let i = 0; i < 50; i++) { try { await fetch(base); break; } catch { await Bun.sleep(100); } }
  expect((await fetch(`${base}/health`)).status).toBe(401);
  expect((await chat({ authorization: "Bearer nope" })).status).toBe(401);
  expect((await chat(h, {})).status).toBe(400);
  expect((await chat({ ...h, "x-provider": "constructor" })).status).toBe(503);
  expect((await chat()).status).toBe(200);
  expect(seen).toHaveLength(1);
  expect(seen[0].auth).toBe("Bearer k1");
  expect(seen[0].body).toMatchObject({ model: "deepseek-flash", max_tokens: 2000, thinking: { type: "disabled" } });
  const g = await chat({ ...h, "x-provider": "gemini" }, { max_tokens: 50, response_format: { type: "json_object" }, messages: [{ role: "system", content: "s" },
    { role: "user", content: [{ type: "text", text: "t" }, { type: "image_url", image_url: { url: "data:image/jpeg;base64,QUJD", detail: "low" } }] }] });
  expect(await g.json()).toMatchObject({ choices: [{ message: { content: "ok" } }], usage: { total_tokens: 10 } });
  expect(seen[1]).toMatchObject({ path: "/models/gemini-3.1-flash-lite:generateContent", key: "g1", auth: null, body: {
    systemInstruction: { parts: [{ text: "s" }] }, contents: [{ role: "user", parts: [{ text: "t" }, { inlineData: { mimeType: "image/jpeg", data: "QUJD" } }] }],
    generationConfig: { mediaResolution: "MEDIA_RESOLUTION_LOW", responseMimeType: "application/json", maxOutputTokens: 50 } } });
  expect((await chat({ ...h, "x-provider": "gemini" }, { messages: [{ role: "user", content: [{ type: "image_url", image_url: { url: "https://x/y.png" } }] }] })).status).toBe(400);
  expect((await chat()).status).toBe(200);
  expect((await chat()).status).toBe(429); // 210 tokens used, cap 150
  const j = await (await fetch(`${base}/health`, { headers: h })).json();
  expect(j).toMatchObject({ providers: ["deepseek", "gemini"], usage: { tokens: 210, calls: 3 } });
});
