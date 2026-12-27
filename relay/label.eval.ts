// Do labels make sense together? A KFC-like page with wrapped names, cut-off text and misread characters. About 1k tokens.
// RELAY=http://127.0.0.1:8788 RELAY_TOKEN=... bun relay/label.eval.ts
const src = await Bun.file(new URL("../app/src/main/java/dev/screenlens/Llm.kt", import.meta.url)).text();
const system = src.split('TRANSLATE_PROMPT = """')[1].split('"""')[0];
type L = [string, number, number, number, number];
const pages: Record<string, L[]> = {
  kfc: [["经典帕尼尼堡王双人餐（7件套）", 4, 30, 70, 2], ["饮料", 4, 36, 8, 1], ["饮料A（1份）", 4, 40, 20, 1],
    ["「柔杆设计杯随机发，以实", 1, 50, 20, 1], ["「两款杯型随机发放，以", 24, 50, 26, 1], ["「两款杯型随机发放，以实物为准", 52, 50, 46, 1],
    ["芒果西柚杨", 1, 53, 19, 1], ["黑糖珍珠轻乳", 25, 53, 24, 1], ["手打柠檬茶(冰/", 53, 53, 24, 1], ["百事可乐无糖", 81, 53, 19, 1],
    ["枝甘露(大杯/中", 1, 55, 19, 1], ["茶(中/热)", 25, 55, 16, 1], ["中)", 53, 55, 6, 1], ["(冰/中)", 81, 55, 12, 1],
    ["默认：黑糖珍珠-中杯", 25, 58, 25, 1], ["默认：标准冰，少", 53, 58, 24, 1], ["默认", 81, 58, 8, 1],
    ["+¥0", 26, 60, 8, 1], ["非可售时间", 54, 60, 14, 1], ["非可售时间", 82, 60, 14, 1], ["饮料B（1份）", 4, 65, 20, 1], ["去结算", 78, 94, 16, 2], ["¥48 已优惠¥21", 6, 94, 20, 2]],
  review: [["人均不到八十踩雷算我的", 5, 20, 60, 2], ["停车不方便建议坐地铁2号线", 5, 26, 70, 2], ["本店概不赊账", 5, 32, 40, 2], ["不推荐他家的招牌鱼", 5, 38, 50, 2], ["预制莱退！退！退！", 5, 44, 50, 2], ["满100减20", 5, 50, 20, 2], ["第二份半价", 5, 56, 20, 2]],
};
const han = /\p{Script=Han}/u;
const encode = (p: L[]) => { let n = 0; return "APP " + (process.env.APP ?? "com.tencent.mm:mini") + "\nSCREEN\n" + p.map(([t, ...b]) => `${han.test(t) ? "T" + ++n : "-"} ${b.join(",")} ${t}`).join("\n"); };
// One new item among many known ones: only that one may be answered.
const lone = pages.kfc.map(([t, ...b]) => `${t === "中)" ? "T1" : "-"} ${b.join(",")} ${t}${t === "中)" || !han.test(t) ? "" : " = Known"}`).join("\n");
const one: any = await (await fetch(`${process.env.RELAY}/chat`, { method: "POST", headers: { authorization: `Bearer ${process.env.RELAY_TOKEN}`, "x-provider": process.env.PROVIDER ?? "gemini" },
  body: JSON.stringify({ max_tokens: 80, messages: [{ role: "system", content: system }, { role: "user", content: "APP com.tencent.mm:mini\nSCREEN\n" + lone }] }) })).json();
console.log("lone item 中) =>", JSON.stringify(one.choices[0].message.content));
for (const [name, p] of Object.entries(pages)) {
  const r = await fetch(`${process.env.RELAY}/chat`, { method: "POST", headers: { authorization: `Bearer ${process.env.RELAY_TOKEN}`, "x-provider": process.env.PROVIDER ?? "gemini" },
    body: JSON.stringify({ max_tokens: 900, messages: [{ role: "system", content: system }, { role: "user", content: encode(p) }] }) });
  const j: any = await r.json(); const out = new Map(j.choices[0].message.content.split("\n").map((l: string) => { const i = l.indexOf("|"); return [Number(l.slice(1, i)), l.slice(i + 1)]; }));
  console.log(`\n== ${name} ${j.usage.total_tokens} tokens`); let n = 0; for (const [t] of p) if (han.test(t)) console.log(`${++n}  ${t}  =>  ${out.get(n) ?? "MISSING"}`);
}
