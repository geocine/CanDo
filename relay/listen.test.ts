import { afterAll, expect, test } from "bun:test";
import { lacks, Listener, type Said } from "./listen";
// A stand-in for Gemini: it answers the n-th piece of sound with the n-th list of messages.
let script: any[][] = []; let atEnd: any[] = []; let setup: any; let got = 0;
const up = Bun.serve({ port: 0, hostname: "127.0.0.1", fetch(r, s) { return s.upgrade(r) ? undefined : new Response("", { status: 400 }); }, websocket: { message(ws, m) {
  const j = JSON.parse(String(m)); const say = (l: any[]) => l.forEach((x) => ws.send(JSON.stringify(x)));
  if (j.setup) { setup = j.setup; got = 0; setTimeout(() => ws.send('{"setupComplete":{}}'), 30); }
  else if (j.realtimeInput.audio) { const l = script[got++] ?? []; if (l[0] === "gone") ws.close(); else say(l); } else if (j.realtimeInput.audioStreamEnd) say(atEnd);
} } });
afterAll(() => { up.stop(true); }); // not awaited: Bun never finishes that once a line was closed from this side
const guess = (text: string) => ({ serverContent: { interimInputTranscription: { text } } });
const sure = (text: string) => ({ serverContent: { inputTranscription: { text }, generationComplete: true }, usageMetadata: { totalTokenCount: 10 } });
const start = { voiceActivity: { type: "ACTIVITY_START" } };
type Written = string | null; // what the whole recording says each time; null: that request fails
async function run(lang: string, s: any[][], end: any[] | null, whole: Written[], o: { url?: string; gap?: number; slow?: number; loud?: number[] } = {}) {
  script = s; atEnd = end ?? [];
  const said: Said[] = []; let n = 0, tokens = 0;
  const all = async () => { const t = whole[Math.min(n++, whole.length - 1)]; await Bun.sleep(o.slow ?? 20); if (t == null) throw new Error("no"); return { text: t, tokens: 5 }; };
  await new Promise<void>((r) => { const l = new Listener(o.url ?? `ws://127.0.0.1:${up.port}`, "k", "m", all, (m) => said.push(m), (t) => tokens += t, r, 150, 250);
    l.take(JSON.stringify({ lang, words: ["Pudong"] })); (async () => { for (const k of s.keys()) { l.take(Buffer.alloc(320, o.loud?.includes(k) ? 0x20 : 0)); await Bun.sleep(o.gap ?? 0); } if (end) { await Bun.sleep(60); l.take("end"); } })(); });
  return { said, tokens, asked: n, last: said.at(-1) as any };
}
const zh = "cmn-Hans-CN", en = "en-US";
test("the whole recording settles what was heard live, and it ends by itself", async () => {
  const r = await run(zh, [[start, guess("没有")], [sure("没有了。")]], null, ["没有了，今天卖完了。"]);
  expect(r.said.slice(0, 3)).toEqual([{ live: "没有" }, { live: "没有了。" }, { live: "没有了，今天卖完了。" }]);
  expect(r.last).toMatchObject({ final: "没有了，今天卖完了。", other: "没有了。", doubt: false });
  expect(r.tokens).toBe(20); // each listening and both writings
  expect(setup.inputAudioTranscription).toEqual({ languageCodes: [zh], customVocabulary: ["Pudong"] });
  expect((await run(zh, [[start, sure("没有了。")]], null, ["没有了"])).said).toContainEqual({ live: "没有了", settled: true });
});
test("a lost or added not is never decided here", async () => {
  expect((await run(zh, [[start, sure("我不想退款")]], null, ["我想退款"])).last).toMatchObject({ final: "我想退款", other: "我不想退款" });
  expect((await run(zh, [[start, sure("我不想退款")]], null, ["我想退款"])).said.some((m: any) => m.settled)).toBe(false);
});
test("a guess that both listeners dropped stays dropped", async () => {
  expect((await run(zh, [[start, guess("可以用现金付款吗")], [sure("不行")]], null, ["不行"])).last).toEqual({ final: "不行", doubt: false, tokens: 20 });
});
test("more speech after a pause is written down again, with nothing twice", async () => {
  const r = await run(zh, [[start, guess("没有")], [sure("没有了。")], [start, guess("你要")], [sure("你要别的吗？")]], null, ["没有了。", "没有了。你要别的吗？"], { gap: 40 });
  expect(r.last.final).toBe("没有了。你要别的吗？");
  expect(r.said).toContainEqual({ live: "没有了。你要" });
});
test("the text of one sentence does not start the pause while the next is being said", async () => {
  // Without that, it ended 150 ms after the first text, in the middle of the second sentence.
  const stop = { voiceActivity: { type: "ACTIVITY_END" } }, wait = Array.from({ length: 4 }, () => [] as any[]);
  const r = await run(zh, [[start], [stop], [start], [sure("可以。")], ...wait, [stop, sure("但是今天不行。")]], null, ["可以。", "可以。但是今天不行。"], { gap: 40 });
  expect(r.last.final).toBe("可以。但是今天不行。");
});
test("an unfinished sentence gets more time, and the phone sets the pause", async () => {
  const took = async (text: string) => { const t = Date.now(); await run(zh, [[start, sure(text)]], null, [text]); return Date.now() - t; };
  const [done, open] = await Promise.all([took("可以。")]).then(async ([d]) => [d, await took("可以，但是……")]);
  expect(open - done).toBeGreaterThan(60);
  const l = new Listener(`ws://127.0.0.1:${up.port}`, "k", "m", async () => ({ text: "", tokens: 0 }), () => {}, () => {}, () => {}) as any;
  l.take(JSON.stringify({ lang: zh, pause: 7000 })); expect([l.pause, l.quiet]).toEqual([7000, 10000]); l.stop();
});
test("words that nobody noticed live are in the end", async () => {
  expect((await run(zh, [[start, sure("可以。")], [], []], null, ["可以。", "可以。但是今天不行。"], { gap: 30 })).last.final).toBe("可以。但是今天不行。");
});
test("somebody who goes on while it is ending is heard", async () => {
  // The pause is over at about 150 ms and the last writing takes 100 ms; they speak again in between.
  const r = await run(zh, [[start, sure("可以。")], [], [], [], [], [start, guess("但是")], [sure("但是今天不行。")]], null, ["可以。", "可以。", "可以。但是今天不行。"], { gap: 40, slow: 100 });
  expect(r.last.final).toBe("可以。但是今天不行。");
});
test("finishing by hand uses all of it, even what was not noticed live", async () => {
  expect((await run(en, [[start, guess("I can eat")]], [sure("I can't eat pork.")], ["I can't eat pork."])).last).toMatchObject({ final: "I can't eat pork.", doubt: false });
  expect((await run(en, [[]], [], ["No."])).last).toMatchObject({ final: "No.", doubt: false });
  expect((await run(zh, [[]], [], ["50"])).last).toMatchObject({ final: "50", doubt: false });
});
test("without the whole recording the live words are shown to be checked, after waiting for the last of them", async () => {
  expect((await run(en, [[start, sure("Yes.")]], [guess("But no peanuts"), sure("But no peanuts.")], [null])).last).toMatchObject({ final: "Yes. But no peanuts.", doubt: true });
  expect((await run(en, [[start, guess("It is spicy")]], [], ["这个很辣"])).last).toMatchObject({ final: "It is spicy", doubt: true });
}, 9_000);
test("a sentence missing from the whole recording is kept", async () => {
  const r = await run(en, [[start, sure("I am allergic to peanuts and shellfish.")], [start, sure("No pork.")]], null, ["I am allergic to peanuts and shellfish."], { gap: 20 });
  expect(r.last).toMatchObject({ final: "I am allergic to peanuts and shellfish. No pork.", other: "I am allergic to peanuts and shellfish." });
});
test("silence and failures end too", async () => {
  expect((await run(en, [[]], null, [""])).last).toMatchObject({ final: "", doubt: false });
  expect((await run(en, [[start]], null, [""])).last).toMatchObject({ final: "" }); // a noise that never became a word
  expect((await run(en, [[]], null, [""], { url: "ws://127.0.0.1:1" })).last).toHaveProperty("error");
  expect((await run("??", [], null, [""])).last).toHaveProperty("error");
});
test("what the whole recording leaves out is noticed", () => {
  for (const [all, said] of [["这个菜可以吃", "这个菜可以吃，里面有花生"], ["这个菜可以吃", "这个菜可以吃但有花生"], ["我们这里有微信支付", "我们这里有微信支付。支付宝。"], ["I am allergic to peanuts.", "I am allergic to peanuts. And nuts."],
    ["It is safe", "It is safe but not for you today"], ["你要别的吗", "没有了。你要别的吗"], ["", "可以"], ["可以", "没有"], ["这个有", "这个有花生"]]) expect([all, said, lacks(all, said)]).toEqual([all, said, true]);
  for (const [all, said] of [["一共 128 款, 您扫这儿就行。", "一共128块，您扫这就行。"], ["五十五块", "55"], ["八点半关门", "8:30关门"], ["我想退款", "我不想退款"], ["不行", "嗯，不行"], ["Can you give me a discount if I buy fifteen?", "Can you give me a discount if I buy 15"],
    ["Yes, but I cannot eat peanuts.", "Yes but I can't eat peanuts"], ["12.5元", "125元"], ["可以。但是今天不行。", "可以"]]) expect([all, said, lacks(all, said)]).toEqual([all, said, false]);
});
test("a left-out clause is asked about", async () => {
  expect((await run(zh, [[start, sure("这个菜可以吃，里面有花生")]], null, ["这个菜可以吃"])).last).toMatchObject({ final: "这个菜可以吃，里面有花生", other: "这个菜可以吃", doubt: true });
});
test("numbers written in another way are both sent", async () => {
  for (const [live, whole] of [["50", "五十五块"], ["8:30", "八点半关门"], ["12.5元", "125元"]]) expect((await run(zh, [[start, sure(live)]], null, [whole])).last).toMatchObject({ final: whole, other: live, doubt: false });
});
test("a word of English is still Chinese, a sentence is not", async () => {
  expect((await run(zh, [[start, sure("OK")]], null, ["OK."])).last).toMatchObject({ final: "OK.", doubt: false });
  for (const [live, whole] of [["不要。", "bell"], ["OK", "不要。"]]) expect((await run(zh, [[start, sure(live)]], null, [whole])).last).toEqual({ final: "不要。", doubt: true, tokens: 20 });
  expect((await run(zh, [[]], [], ["bell"])).last).toMatchObject({ final: "bell", doubt: true });
  expect((await run(zh, [[start, sure("我要买iPhone充电器")]], null, ["我要买 iPhone 充电器"])).last.doubt).toBe(false);
  expect((await run(zh, [[start, sure("这个很辣")]], null, ["This is very spicy"])).last).toMatchObject({ final: "这个很辣", doubt: true });
});
test("one listener alone settles nothing", async () => {
  for (const whole of [null, ""]) {
    const r = await run(zh, [[start, sure("我想退款")]], null, [whole]);
    expect(r.said.some((m: any) => m.settled)).toBe(false);
    expect(r.last).toMatchObject({ final: "我想退款", doubt: true });
  }
});
test("a line that breaks in the middle leaves a doubt", async () => {
  expect((await run(zh, [[start, sure("可以")], ["gone"]], null, ["可以"], { gap: 60 })).last).toMatchObject({ final: "可以", doubt: true });
});
test("a sound while it is ending is listened to, noticed live or not", async () => {
  const quiet = Array.from({ length: 5 }, () => [] as any[]);
  const r = await run(zh, [[start, sure("可以。")], ...quiet, [], []], null, ["可以。", "可以。", "可以。但是不行。"], { gap: 40, slow: 100, loud: [5, 6] });
  expect(r.last.final).toBe("可以。但是不行。");
});
test("writing it down again and again has a limit", async () => {
  let n = 0; const l = new Listener("ws://127.0.0.1:1", "k", "m", async () => { n++; return { text: "x", tokens: 0 }; }, () => {}, () => {}, () => {}) as any;
  l.bytes = 3_840_000; l.read = l.bytes * 4 + 1_920_001; l.sound = [Buffer.alloc(2)]; l.parts = ["x"];
  await l.early(); await l.rest(); expect(n).toBe(0);
});
