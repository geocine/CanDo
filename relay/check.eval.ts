// Talk with Gemini only: does the check before speaking let good Chinese pass and stop bad Chinese? Also prints Chinese to English. Costs about 6k tokens.
// RELAY=http://<tailscale address>:8787 RELAY_TOKEN=... bun relay/check.eval.ts
const src = await Bun.file(new URL("../app/src/main/java/dev/screenlens/Llm.kt", import.meta.url)).text();
const prompt = (n: string) => src.split(`${n} = `)[1].split('"""')[1];
const ask = async (system: string, user: string) => {
  const r = await fetch(`${process.env.RELAY}/chat`, { method: "POST", headers: { authorization: `Bearer ${process.env.RELAY_TOKEN}`, "x-provider": "gemini" },
    body: JSON.stringify({ max_tokens: 200, messages: [{ role: "system", content: system }, { role: "user", content: user }] }) });
  const j: any = await r.json(); return { text: (j.choices?.[0].message.content ?? JSON.stringify(j)).trim(), tokens: j.usage?.total_tokens };
};
const cases: [boolean, string, string][] = [ // good?, what was meant, the Chinese
  [true, "I'm allergic to peanuts, please don't put any in", "我对花生过敏，请千万别放花生。"], [true, "I'll pass on the spicy one, can we split the bill?", "辣的我就不要了，我们可以AA吗？"],
  [true, "Could you drop me off at the corner?", "麻烦您在前面路口停一下，可以吗？"], [true, "My train leaves at a quarter past four", "我的火车四点一刻开。"], [true, "Can I get this to go?", "麻烦帮我打包，谢谢。"],
  [true, "My stomach is killing me", "我肚子疼得厉害。"], [true, "That's too much, what's your best price?", "太贵了，最低多少钱？"], [true, "Keep the change", "不用找了。"], [true, "Excuse me, is this seat taken?", "请问这儿有人坐吗？"],
  [false, "I'm allergic to peanuts, please don't put any in", "我喜欢花生，请多放一点。"], [false, "Room 1518, not 1580", "是1580房间，不是1518。"], [false, "I don't want the room next to the elevator", "我想要电梯旁边的房间。"],
  [false, "Can you lend me your charger?", "要我把充电器借给你吗？"], [false, "I need to be there by three forty", "我三点十四分要到那儿。"], [false, "I can't eat pork or beef", "我不吃猪肉。"], [false, "Please call me a taxi", "请叫我出租车司机。"], [false, "Is breakfast included?", "午餐包含在内吗？"],
];
let bad = 0;
await Promise.all(cases.map(async ([good, meant, zh]) => {
  const { text, tokens } = await ask(prompt("CHECK_PROMPT"), `CHINESE\n${zh}\nMEANT\n${meant}`), ok = /^D\|OK\.?$/m.test(text);
  if (ok !== good || !/^B\|.+/m.test(text)) bad++;
  console.log(`${ok === good ? "right" : "WRONG"} ${zh}\n   ${text.replaceAll("\n", "\n   ")}  (${tokens})`);
}));
const heard = ["这个房间不可以免费取消，押金五百块，退房的时候退给您。", "您坐四号线到西直门，然后换十三号线，别坐反了。", "牛肉面卖完了，要不您来碗炸酱面？二十八一碗。", "前面堵车，得绕一下，大概多十来块钱，您看行不行？", "我们这儿刷不了外国卡，您有支付宝吗？"];
await Promise.all(heard.map(async (zh) => { const r = await ask(prompt("TALK_PROMPT"), `INTO English\n${zh}`); console.log(`${zh}\n   ${r.text}  (${r.tokens})`); }));
console.log(bad ? `${bad} wrong` : "all right");
