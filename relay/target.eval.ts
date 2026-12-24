// Does the model point at the right one of several identical buttons? Costs about 10k tokens.
// RELAY=http://127.0.0.1:8788 RELAY_TOKEN=... PROVIDER=gemini bun relay/target.eval.ts
const src = await Bun.file(new URL("../app/src/main/java/dev/screenlens/Llm.kt", import.meta.url)).text();
const system = src.split('ASK_PROMPT = """')[1].split('"""')[0];
const dishes = [["宫保鸡丁", "kung pao chicken"], ["麻婆豆腐（微辣）", "mapo tofu"], ["西红柿炒鸡蛋", "tomato and egg"], ["扬州炒饭", "fried rice"], ["珍珠奶茶 少冰半糖", "milk tea"], ["酸辣汤", "hot and sour soup"]];
const rows = ["练习餐厅|3 13 55 2 ", "外卖|9 21 7 1*", "堂食|34 21 7 1*", "优惠券|82 21 10 1*"]; const want: number[] = [];
dishes.forEach(([zh], i) => { const y = 28 + i * 11; rows.push(`${zh}|3 ${y} 30 2 `, `¥${18 + i * 4} 月售${300 + i * 77}|3 ${y + 4} 20 1 `, `选规格|84 ${y + 8} 10 1*`); want.push(rows.length); });
rows.push("合计 ¥64|3 94 17 2 ", "去结算|79 94 10 1*");
const screen = rows.map((r, i) => { const [t, p] = r.split("|"); return `${i + 1} ${p.slice(0, -1).split(" ").join(",")}${p.at(-1)}${t}`; }).join("\n");
const phr = ["I want to order the %", "Add one % to my order"];
let ok = 0, n = 0;
await Promise.all(dishes.flatMap(([, en], i) => phr.map(async (p) => {
  const r = await fetch(`${process.env.RELAY}/chat`, { method: "POST", headers: { authorization: `Bearer ${process.env.RELAY_TOKEN}`, "x-provider": process.env.PROVIDER ?? "gemini" },
    body: JSON.stringify({ max_tokens: 350, response_format: { type: "json_object" }, messages: [{ role: "system", content: system }, { role: "user", content: `APP com.example\nSCREEN\n${screen}\nGOAL ${p.replace("%", en)}\nQUESTION What one thing do I tap or do next to reach my goal?` }] }) });
  const a = JSON.parse((await r.json()).choices[0].message.content); n++;
  if (a.target === want[i]) ok++; else console.log(`miss: ${en} wanted ${want[i]} got ${a.target}: ${a.answer}`);
})));
console.log(`${ok}/${n} correct targets`);
