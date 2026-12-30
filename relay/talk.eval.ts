// Prints English turned into Chinese, for judging by eye that it reads like something a local would say. Costs about 5k tokens.
// RELAY=http://<tailscale address>:8787 RELAY_TOKEN=... PROVIDER=deepseek bun relay/talk.eval.ts
const src = await Bun.file(new URL("../app/src/main/java/dev/screenlens/Llm.kt", import.meta.url)).text();
const system = src.split("TALK_PROMPT = ")[1].split('"""')[1];
const cases = ["I'm good, thanks, I'm full", "Can you give me a hand with this bag?", "Is it okay if I just look around?", "Can we split the bill?", "I'll pass on the spicy one", "Could you drop me off at the corner?", "How long is the wait for a table for two?", "My stomach is killing me",
  "Do you take cards? My Alipay is not going through", "Keep the change", "That's too much, what's your best price?", "I'm running late, can you step on it?", "I don't want the room next to the elevator", "Can I get this to go?", "I can't come before 8:30, sorry"];
await Promise.all(cases.map(async (say) => {
  const r = await fetch(`${process.env.RELAY}/chat`, { method: "POST", headers: { authorization: `Bearer ${process.env.RELAY_TOKEN}`, "x-provider": process.env.PROVIDER ?? "deepseek" },
    body: JSON.stringify({ max_tokens: 200, messages: [{ role: "system", content: system }, { role: "user", content: `Now the TRAVELLER says this. Put it INTO Simplified Chinese:\n${say}` }] }) });
  const j: any = await r.json();
  console.log(`${say}\n   ${j.choices?.[0].message.content ?? JSON.stringify(j)}  (${j.usage?.total_tokens})`);
}));
