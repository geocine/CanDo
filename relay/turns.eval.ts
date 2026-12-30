// Counts replies in the wrong language when the line before was in the other one. Costs about 200 tokens a line.
// RELAY=http://<tailscale address>:8787 RELAY_TOKEN=... bun relay/turns.eval.ts
const kt = await Bun.file(new URL("../app/src/main/java/dev/screenlens/Llm.kt", import.meta.url)).text();
const system = kt.split("TALK_PROMPT = ")[1].split('"""')[1];
const cases: [string, string, boolean][] = [
  ["TRAVELLER: Yes, but I can not eat peanuts.", "没有了，今天卖完了，你要不要看看别的？", false], ["TRAVELLER: Yes, but I can not eat peanuts.", "一共128块，您扫这就行。", false],
  ["TRAVELLER: How much is it?", "三十五。", false], ["TRAVELLER: Is there a toilet here?", "往前走两百米，左转。", false], ["TRAVELLER: Can I pay by card?", "不行，只能扫码。", false],
  ["TRAVELLER: Two iced lattes please.", "要热的还是冰的？", false], ["TRAVELLER: Where is the station?", "你跟我来。", false], ["TRAVELLER: I have a reservation.", "麻烦出示一下护照。", false],
  ["LOCAL: 要热的还是冰的？", "Cold, less sugar please.", true], ["LOCAL: 一共128块。", "Can you make it cheaper?", true], ["LOCAL: 不行，只能扫码。", "My Alipay does not work.", true], ["LOCAL: 您几位？", "Two people.", true],
];
const ask = (say: string, into: boolean, before: string) => `EARLIER\n${before}\n` + (process.env.OLD ? `INTO ${into ? "Simplified Chinese" : "English"}\n${say}` : `Now the ${into ? "TRAVELLER" : "LOCAL"} says this. Put it INTO ${into ? "Simplified Chinese" : "English"}:\n${say}`);
let bad = 0, n = 0;
await Promise.all(cases.flatMap((c) => Array(Number(process.env.TIMES ?? 3)).fill(c)).map(async ([before, say, into]) => {
  const r = await fetch(`${process.env.RELAY}/chat`, { method: "POST", headers: { authorization: `Bearer ${process.env.RELAY_TOKEN}`, "x-provider": "gemini" },
    body: JSON.stringify({ max_tokens: 200, messages: [{ role: "system", content: system }, { role: "user", content: ask(say, into, before) }] }) });
  const t = String((await r.json() as any).choices?.[0].message.content); n++;
  if (/[㐀-鿿]/.test(t) !== into) { bad++; console.log(`WRONG ${say} -> ${t}`); } else if (process.env.SHOW) console.log(`${say} -> ${t}`);
}));
console.log(`${n - bad} of ${n} in the right language`);
