// One person speaking, from the first sound to the last word.
// Gemini's live transcription writes the words while they are spoken and hears when the speaker stops. It is quick, but it can skip a faint sentence
// or leave one out of its final text. So at each pause the whole recording is written down once more. That text counts.
// Where the two differ, both go to the phone: it asks which is right when that is about a "not", a number or something left out.
// Neither writes anything for noise or silence. Gemini's general models do: they invent whole sentences.

export type Whole = (sound: Buffer, words: string[]) => Promise<{ text: string; tokens: number }>;
/** The whole recording at once: about a second, and nothing is skipped. */
export const transcribe = (url: string, key: string, model = "gemini-transcribe-1"): Whole => async (sound, words) => {
  const r = await fetch(`${url}/${model}:generateContent`, { method: "POST", headers: { "content-type": "application/json", "x-goog-api-key": key }, signal: AbortSignal.timeout(6_000),
    body: JSON.stringify({ contents: [{ parts: [{ inlineData: { mimeType: "audio/pcm;rate=16000", data: sound.toString("base64") } }] }],
      // No language is given: with one, it left out sentences it wrote down without.
      generationConfig: words.length ? { audioTranscriptionConfig: { customVocabulary: words } } : {} }) });
  if (!r.ok) throw new Error(`transcribe ${r.status}`);
  const j: any = await r.json();
  return { text: (j.candidates?.[0]?.content?.parts ?? []).map((p: any) => p.text ?? "").join("").trim(), tokens: j.usageMetadata?.totalTokenCount ?? 0 };
};

/**
 * [settled]: Gemini is sure of all of it, so its translation can start while we wait whether more is said.
 * [other]: what the second listener made of it, when that is not the same. [doubt]: a person has to look, because only guesses were left or one of the two lacks something.
 */
export type Said = { live: string; settled?: boolean } | { final: string; other?: string; doubt: boolean; tokens: number } | { error: string };

const NUMBER = /\d+(?:[.:,]\d+)*|[零〇一二两三四五六七八九十百千万点]+|\b(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|(?:thir|four|fif|six|seven|eigh|nine)teen|(?:twen|thir|for|fif|six|seven|eigh|nine)ty|hundred|thousand)\b/g;
/** Chinese characters and other words, one by one. Numbers are all the same here, however they are written: the phone compares them. */
const pieces = (s: string) => s.toLowerCase().replace(NUMBER, " # ").replace(/#(?:\s*#)+/g, "#").match(/#|\p{Script=Han}|(?:(?!\p{Script=Han})[\p{L}\p{M}'’])+/gu)?.filter((w) => !/^(嗯|啊|呃|哦|um|uh|er|oh)$/.test(w)) ?? [];
/** The same words, whatever the punctuation. 12.5 is not 125. */
const plain = (s: string) => s.toLowerCase().replace(/(?<=\d)[.:](?=\d)|[^\p{L}\p{N}]/gu, (c) => c === "." || c === ":" ? c : "").replace(/(?<!\d)[.:]|[.:](?!\d)/g, "");

/** Was something said that [all] leaves out? The words are matched in order and each only once, so a repeated word does not hide a lost one. */
export function lacks(all: string, said: string) {
  const a = pieces(all), clauses = said.split(/(?<!\d)[.,:]|[.,:](?!\d)|[，。！？；、!?;\n]/).map(pieces).filter((c) => c.length), b = clauses.flat();
  const most = Array.from({ length: b.length + 1 }, () => new Uint16Array(a.length + 1)); // how many match from here on
  for (let i = b.length - 1; i >= 0; i--) for (let j = a.length - 1; j >= 0; j--) most[i][j] = b[i] === a[j] ? most[i + 1][j + 1] + 1 : Math.max(most[i + 1][j], most[i][j + 1]);
  const found: boolean[] = [];
  let i = 0, j = 0, from = 0, at = 0; // [from], [at]: just after the last match
  const hole = (n = 3) => (i - from) - (j - at) >= n; // left out, not merely heard as something else
  while (i < b.length && j < a.length) {
    if (b[i] === a[j]) { if (hole()) return true; found[i++] = true; j++; from = i; at = j; }
    else if (most[i][j + 1] >= most[i + 1][j]) j++; else i++;
  }
  i = b.length; j = a.length;
  if (hole(2)) return true; // the end is what gets cut off
  let n = 0;
  return clauses.some((c) => { let hit = 0; for (const _ of c) if (found[n++]) hit++; return hit * 2 < c.length; });
}
/** Somebody who stops here is thinking, not done. */
const OPEN = /(?:\b(?:and|but|or|because|so|if|then|with|without|the|a|an|to|of|for|from|at|my|is|are|um+|uh+|er+)|然后|但是|可是|不过|因为|所以|如果|还有|或者|而且|就是|的话|嗯|呃|和|跟)[^\p{L}\p{N}]*$/iu;
const loudness = (b: Buffer) => { let sum = 0; for (let i = 0; i + 1 < b.length; i += 2) sum += b.readInt16LE(i) ** 2; return Math.sqrt(sum / Math.max(1, b.length >> 1)); };

export class Listener {
  private up?: WebSocket;
  private ready = false;
  private waiting: string[] = []; // sound that came before Gemini was ready
  private parts: string[] = []; // sentences the live listener has settled
  private guess = ""; // the one being spoken
  private base = ""; // the whole recording as last written down, to show in place of the first [basis] parts
  private basis = 0;
  private sound: Buffer[] = [];
  private bytes = 0;
  private read = 0; // bytes written down again so far, which is what costs money
  private news = 0; // goes up with everything heard live
  private words: string[] = [];
  private speaking = false; private due = 0; // sentences that ended and are still to be written down
  private ending = false; // the speaker said so
  private over = false;
  private tokens = 0;
  private gap = " ";
  private settled?: () => void;
  private timer?: Timer;
  private limit?: Timer;

  // People stop to think for two or three seconds in the middle of a sentence. Whoever is in a hurry can press the button. The phone may ask for another [pause].
  constructor(private url: string, private key: string, private model: string, private whole: Whole, private tell: (m: Said) => void, private spend: (tokens: number) => void, private closed: () => void,
    private pause = 3_500, private quiet = 10_000) {}

  /** First {lang, words}, then 16 kHz sound, then "end" if the speaker says so. */
  take(m: string | Buffer) {
    if (this.over) return;
    if (typeof m !== "string") {
      if (!this.up || this.ending) return;
      this.sound.push(Buffer.from(m)); this.bytes += m.length;
      this.send({ realtimeInput: { audio: { data: m.toString("base64"), mimeType: "audio/pcm;rate=16000" } } });
      return;
    }
    if (m === "end") return this.end();
    if (this.up) return;
    let lang = "", words: string[] = [];
    try { const j = JSON.parse(m); lang = String(j.lang); words = (Array.isArray(j.words) ? j.words : []).slice(0, 200).map((w: any) => String(w).slice(0, 60)); if (j.pause >= 1_000) { this.pause = Math.min(+j.pause, 60_000); this.quiet = Math.max(this.quiet, this.pause); } } catch {}
    if (!/^[\w-]{2,20}$/.test(lang)) return this.fail("Bad request");
    if (/^(cmn|zh|yue|ja)/.test(lang)) this.gap = "";
    this.words = words;
    this.open(lang);
  }

  private open(lang: string) {
    const up = this.up = new WebSocket(this.url, { headers: { "x-goog-api-key": this.key } } as any);
    // Automatic detection of speech: with push-to-talk the final text leaves out what was said before a pause.
    up.onopen = () => up.send(JSON.stringify({ setup: { model: `models/${this.model}`, generationConfig: { responseModalities: ["TEXT"] },
      inputAudioTranscription: { languageCodes: [lang], ...(this.words.length ? { customVocabulary: this.words } : {}) } } }));
    up.onmessage = (e) => { let j: any; try { j = JSON.parse(typeof e.data === "string" ? e.data : Buffer.from(e.data as any).toString()); } catch { return this.fail("Unreadable reply from Gemini"); } this.hear(j); };
    up.onerror = () => this.fail("Gemini could not be reached from home");
    up.onclose = () => this.fail("Gemini stopped listening");
    this.after(this.quiet);
    this.limit = setTimeout(() => this.end(), 120_000);
  }

  private send(o: object) { const s = JSON.stringify(o); if (this.ready) this.up!.send(s); else this.waiting.push(s); }
  /** Something always happens next, so nobody holds a phone that waits for ever. */
  private after(ms: number) { clearTimeout(this.timer); if (!this.ending) this.timer = setTimeout(() => this.rest(), ms - this.lead); }
  /** The last writing takes about a second, so it starts that much before the pause is over. */
  private get lead() { return Math.min(1_000, this.pause * .3); }
  private used(n: number) { this.tokens += n; if (n) this.spend(n); }

  private hear(j: any) {
    this.used(j.usageMetadata?.totalTokenCount ?? 0);
    if (this.over) return;
    if (j.setupComplete) { this.ready = true; for (const s of this.waiting.splice(0)) this.up!.send(s); }
    const c = j.serverContent ?? {};
    if (j.voiceActivity?.type === "ACTIVITY_START") { this.news++; this.speaking = true; this.after(this.quiet); }
    const guess = c.interimInputTranscription?.text;
    if (guess) { this.news++; this.guess = guess; this.after(this.quiet); this.tell({ live: this.shown() }); }
    if (c.inputTranscription) {
      const text = String(c.inputTranscription.text ?? "").trim();
      this.news++; this.guess = ""; if (text) this.parts.push(text);
      this.tell({ live: this.shown() });
      this.settled?.();
      if (this.due) this.due--; else this.speaking = false;
      if (!this.ending) this.early();
    }
    if (j.voiceActivity?.type === "ACTIVITY_END") { this.speaking = false; if (!c.inputTranscription) this.due++; }
    // The text of a sentence often comes when the next one has begun: then nobody is pausing.
    if (j.voiceActivity?.type === "ACTIVITY_END" || c.inputTranscription) this.after(this.speaking || !this.parts.length ? this.quiet : this.pause < 60_000 && OPEN.test(this.live()) ? this.pause * 1.75 : this.pause);
  }

  private join(l: string[]) { return l.map((s) => s.trim()).filter(Boolean).join(this.gap); }
  private live() { return this.join([...this.parts, this.guess]); }
  private shown() { return this.join([this.base, ...this.parts.slice(this.basis), this.guess]); }

  /** Everything recorded until now, or null when that did not work. */
  private write() {
    this.read += this.bytes;
    return this.whole(Buffer.concat(this.sound), this.words).then((r) => { this.used(r.tokens); return r.text.trim(); }, () => null);
  }

  /** At a pause: show it settled, so that its translation can start. Not when that would mean paying for a long recording again and again. */
  private async early() {
    if (this.read > this.bytes * 2 + 960_000) return;
    const news = this.news, n = this.parts.length;
    const text = await this.write();
    if (!text || this.over || this.ending || news !== this.news) return; // one listener alone settles nothing
    const { best, other, doubt } = this.pick(text);
    this.base = best; this.basis = n;
    this.tell({ live: best, ...(other || doubt ? {} : { settled: true }) });
  }

  /** Not the language that was to be spoken. A Chinese "OK" is fine, unless [strict]. */
  private foreign(s: string, strict = false) {
    const all = pieces(s).filter((w) => w !== "#"), han = all.filter((w) => /\p{Script=Han}/u.test(w)).length, rest = all.length - han;
    return this.gap ? han > rest : rest > han && (rest > 2 || strict && !han);
  }

  /** The best text, the other one where they differ, and whether somebody has to look at it. */
  private pick(text: string | null): { best: string; other?: string; doubt: boolean } {
    const live = this.live();
    if (!text) return { best: live, doubt: !!live };
    if (!live) return { best: text, doubt: this.foreign(text, true) };
    // "bell" for a short 不要: no choice to give to anybody.
    if (this.foreign(text, true) !== this.foreign(live, true)) return { best: this.foreign(text, true) ? live : text, doubt: true };
    const doubt = this.foreign(text);
    if (plain(text) === plain(live)) return { best: text, doubt };
    return lacks(text, live) ? { best: live, other: text, doubt: true } : { best: text, other: live, doubt };
  }

  /** Nobody has said anything for a while. */
  private async rest() {
    if (this.over || this.ending) return;
    const news = this.news;
    const all = this.sound.slice(-100).map(loudness).sort((a, b) => a - b), quiet = all[all.length / 5 | 0] ?? 0; // how loud it is between words, even when somebody is speaking now
    let text: string | null = "";
    for (let n = 0; n < 3 && this.bytes; n++) {
      if (this.read > this.bytes * 4 + 1_920_000) { text = null; break; } // paid for often enough: the speaker is asked instead
      const upto = this.sound.length;
      // Live words come up to 0.4 s after they are spoken, so a sound in the meantime may be somebody going on.
      [text] = await Promise.all([this.write(), Bun.sleep(this.lead)]);
      if (this.over || this.ending || news !== this.news) return; // going on has set the timer again
      if (!this.sound.slice(upto).some((b) => loudness(b) > Math.max(300, quiet * 2.5))) break;
    }
    this.finish(text);
  }

  /** The speaker is done. Both listeners get a moment for the last words. */
  private async end() {
    if (this.ending || this.over) return;
    if (!this.up) return this.fail("Nothing was said");
    this.ending = true; clearTimeout(this.timer);
    const last = new Promise<void>((r) => { this.settled = r; });
    this.send({ realtimeInput: { audioStreamEnd: true } });
    const soon = Bun.sleep(700), late = Bun.sleep(2_500);
    const text = await this.write();
    await Promise.race([last, text === null ? late : soon]);
    if (!this.over) this.finish(text);
  }

  /** [cut]: the line broke while somebody may still have been speaking. */
  private finish(text: string | null, cut = false) {
    const { best: final, other, doubt } = this.pick(text);
    this.over = true; // before telling: whoever is told may close the line
    // A guess counts only when the whole recording says the same.
    this.tell({ final, ...(other ? { other } : {}), doubt: !!final && (doubt || cut || !!this.guess && final !== text), tokens: this.tokens });
    this.close();
  }

  private fail(error: string) {
    if (this.over || this.ending) return; // when ending, the whole recording is on its way
    if (this.live()) { this.ending = true; clearTimeout(this.timer); this.write().then((t) => { if (!this.over) this.finish(t, true); }); return; }
    this.over = true; this.tell({ error }); this.close();
  }
  /** The phone went away. */
  stop() { if (this.over) return; this.over = true; this.close(); }
  private close() { clearTimeout(this.timer); clearTimeout(this.limit); this.sound = []; this.up?.close(); this.closed(); }
}
