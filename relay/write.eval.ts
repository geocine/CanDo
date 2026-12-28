// Ask as a conversation: is there Chinese to copy when it is needed, and none when it is not? Costs about 9k tokens.
// RELAY=http://127.0.0.1:8788 RELAY_TOKEN=... bun relay/write.eval.ts
const src = await Bun.file(new URL("../app/src/main/java/dev/screenlens/Llm.kt", import.meta.url)).text();
const system = src.split('ASK_PROMPT = """')[1].split('"""')[0];
const screen = "1 4,6,60,3*搜索商品或店铺\n2 85,6,10,3*搜索\n3 5,14,20,3*外卖\n4 30,14,20,3*超市\n5 5,30,50,3 瑞幸咖啡（人民广场店）\n6 5,34,30,2 月售2000+ 起送¥20\n7 5,80,40,3*备注 口味、偏好等\n8 70,92,25,4*去结算";
const said = "CONVERSATION\nQ How do I write iced coffee in Chinese? A Put it in the search box at the top. TYPE 冰咖啡\n";
const cases: [boolean, string, string][] = [ // Chinese expected?, before, now
  [true, "", "I need to type iced americano in Chinese"], [true, "", "how do I search for hotpot"], [true, "", "tell the seller no onions please"], [true, "", "Give me the Chinese characters for lactose free milk"],
  [true, said, "less sugar version"], [true, said, "now a note asking them to call me on [#1] when they arrive"], [true, "", "I want to order bubble tea"], [true, said, "and in Chinese for oat latte?"],
  [false, "", "What is this shop?"], [false, "", "How do I pay?"], [false, said, "What does the button on the bottom do?"],
];
let bad = 0;
await Promise.all(cases.map(async ([want, before, q]) => {
  const r = await fetch(`${process.env.RELAY}/chat`, { method: "POST", headers: { authorization: `Bearer ${process.env.RELAY_TOKEN}`, "x-provider": process.env.PROVIDER ?? "gemini" },
    body: JSON.stringify({ max_tokens: 500, response_format: { type: "json_object" }, messages: [{ role: "system", content: system }, { role: "user", content: `APP com.sankuai.meituan\nSCREEN\n${screen}\n${before}QUESTION ${q}` }] }) });
  const j: any = await r.json(), a = JSON.parse(j.choices[0].message.content), ok = (a.write?.length > 0) === want && (!q.includes("[#1]") || JSON.stringify(a.write).includes("[#1]"));
  if (!ok) bad++;
  console.log(`${ok ? "ok  " : "MISS"} ${q}\n     ${a.answer} -> ${a.target}  ${(a.write ?? []).map((w: any) => `${w.zh} (${w.en})`).join(" | ")}  (${j.usage.total_tokens})`);
}));
console.log(`${cases.length - bad}/${cases.length} right`);
