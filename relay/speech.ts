// Speech to text on this PC's graphics card: Qwen3-ASR in llama.cpp, see speech/setup.ps1.
// It loads when a recording needs it, stays while it is used, and is ended after some minutes without work, which gives all memory back.
// Sound is only ever in memory. Nothing said is written to disk or logged.
import { existsSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { randomBytes } from "node:crypto";
import { createServer } from "node:net";
import { tmpdir } from "node:os";

export type Heard = { text: string; language: string; sure: number; odd: boolean; unsure: string[] };
type State = "absent" | "off" | "loading" | "ready" | "failed";
export class SpeechError extends Error { constructor(message: string, readonly status: number) { super(message); } }

type Token = { token: string; logprob: number };
/** What the model wrote and how sure it was. Its confidence tells well when it made something up: see README. */
export function judge(content: string, language: string, tokens: Token[], seconds: number): Heard {
  const text = content.trim(), said: [string, number][] = [];
  let on = !tokens.some((t) => t.token.includes("<asr_text>"));
  for (const t of tokens) { if (t.token.includes("<asr_text>")) on = true; else if (on && /[\p{L}\p{N}\uFFFD]/u.test(t.token)) said.push([t.token.trim(), Math.exp(t.logprob)]); }
  const sure = said.length ? said.reduce((a, [, p]) => a + p, 0) / said.length : text ? 1 : 0;
  // From noise it writes the same thing over and over, or more than anybody can say in the time.
  const raw = Buffer.from(text), size = (text.match(/\p{Script=Han}/gu)?.length ?? 0) + 2 * (text.match(/[A-Za-z0-9']+/g)?.length ?? 0);
  const odd = size > 6 + 9 * seconds || (raw.length > 60 && raw.length / Bun.deflateSync(raw).length > 2.6);
  return { text, language: language.replace(/^language\s*/i, "").trim(), sure: Math.round(sure * 1000) / 1000, odd, unsure: said.filter(([w, p]) => p < 0.9 && !w.includes("\uFFFD")).map(([w]) => w).slice(0, 12) };
}

export type Options = { server: string[]; files: string[]; ffmpeg?: string; idle?: number; pid?: string; needs?: number };

export class Speech {
  private child?: ReturnType<typeof Bun.spawn>;
  private now: State = "off";
  private why = ""; private failed = 0;
  private loading?: Promise<void>;
  private url = ""; private key = "";
  private busy = 0; private queued = 0;
  private free: (() => void)[] = [];
  private rest?: Timer;

  constructor(private o: Options) {
    // A relay that was killed can leave its speech process behind.
    if (o.pid && existsSync(o.pid)) {
      const id = Number(readFileSync(o.pid, "utf8")); rmSync(o.pid, { force: true });
      const name = id ? Bun.spawnSync(["tasklist", "/fi", `pid eq ${id}`, "/nh", "/fo", "csv"], { windowsHide: true }).stdout.toString() : "";
      if (name.includes("llama-server.exe")) try { process.kill(id); } catch {}
    }
  }

  get state(): State {
    if (this.now === "failed" && Date.now() - this.failed > 30_000) this.now = "off"; // the graphics card may be free again, so it can be tried once more
    return (this.now === "off" || this.now === "failed") && !this.o.files.every((f) => existsSync(f)) ? "absent" : this.now;
  }
  get status() { return { state: this.state, waiting: this.busy + this.queued, ...(this.now === "failed" ? { why: this.why } : {}) }; }

  load(): Promise<void> {
    if (this.state === "absent") return Promise.reject(new SpeechError("Speech is not set up on the home PC. Run relay/speech/setup.ps1 there.", 503));
    if (this.now === "ready") { this.touch(); return Promise.resolve(); }
    return (this.loading ??= this.start().finally(() => { this.loading = undefined; }));
  }

  /** Give the memory back now. */
  unload() { this.end("off", "Unloaded."); }

  async hear(audio: Uint8Array, before: string): Promise<Heard> {
    if (this.queued > 60) throw new SpeechError("The home PC has too many recordings waiting.", 429);
    // Four at once, as many as the server has places for.
    this.queued++;
    try { while (this.busy >= PLACES) await new Promise<void>((go) => this.free.push(go)); } finally { this.queued--; }
    this.busy++;
    try {
      const [wav] = await Promise.all([this.wav(audio), this.load()]);
      const seconds = (wav.length - 44) / 32_000;
      const ask = async () => {
        const res = await fetch(`${this.url}/v1/chat/completions`, {
          method: "POST", headers: { "content-type": "application/json", authorization: `Bearer ${this.key}` }, signal: AbortSignal.timeout(40_000),
          body: JSON.stringify({ temperature: 0, logprobs: true, top_logprobs: 1, max_tokens: Math.round(24 + 9 * seconds), messages: [
            ...(before ? [{ role: "system", content: before }] : []),
            { role: "user", content: [{ type: "input_audio", input_audio: { data: Buffer.from(wav).toString("base64"), format: "wav" } }] }] }),
        });
        if (!res.ok) throw new SpeechError(`The speech model failed (${res.status}).`, 502);
        return (await res.json()) as any;
      };
      const c = (await ask()).choices[0];
      return judge(c.message.content ?? "", c.message.reasoning_content ?? "", c.logprobs?.content ?? [], seconds);
    } catch (e) {
      if (e instanceof SpeechError) throw e;
      throw new SpeechError((e as Error).name === "TimeoutError" ? "The speech model took too long." : "The speech model stopped.", 503);
    } finally { this.busy--; this.free.shift()?.(); this.touch(); }
  }

  private touch() { clearTimeout(this.rest); if (this.now === "ready") this.rest = setTimeout(() => (this.busy ? this.touch() : this.unload()), this.o.idle ?? 600_000); }

  /** Any sound into what the model reads. */
  private async wav(audio: Uint8Array): Promise<Uint8Array> {
    if (!this.o.ffmpeg) return audio;
    const p = Bun.spawn([this.o.ffmpeg, "-v", "error", "-i", "pipe:0", "-t", "60", "-ac", "1", "-ar", "16000", "-f", "s16le", "pipe:1"], { stdin: audio, stdout: "pipe", stderr: "ignore", windowsHide: true, cwd: tmpdir(), env: small() });
    let pcm = new Uint8Array(await new Response(p.stdout).arrayBuffer());
    if (await p.exited || !pcm.length) throw new SpeechError("The sound could not be read.", 400);
    if (pcm.length < SHORT) { const more = new Uint8Array(SHORT); more.set(pcm); pcm = more; } // the end of a word: the model needs some quiet around it
    const h = Buffer.alloc(44);
    h.write("RIFF", 0); h.writeUInt32LE(36 + pcm.length, 4); h.write("WAVEfmt ", 8); h.writeUInt32LE(16, 16); h.writeUInt16LE(1, 20); h.writeUInt16LE(1, 22);
    h.writeUInt32LE(16_000, 24); h.writeUInt32LE(32_000, 28); h.writeUInt16LE(2, 32); h.writeUInt16LE(16, 34); h.write("data", 36); h.writeUInt32LE(pcm.length, 40);
    return Buffer.concat([h, pcm]);
  }

  private async start() {
    this.now = "loading"; this.why = "";
    const began = Date.now();
    try {
      if (this.o.needs) {
        const q = Bun.spawn(["nvidia-smi", "--query-gpu=memory.free", "--format=csv,noheader,nounits"], { stdout: "pipe", stderr: "ignore", windowsHide: true });
        const free = parseInt(await new Response(q.stdout).text());
        if (free < this.o.needs) throw new SpeechError(`The home PC's graphics card is busy: ${(free / 1024).toFixed(1)} GB free, ${(this.o.needs / 1024).toFixed(0)} GB needed.`, 503);
      }
      const port = await new Promise<number>((ok, bad) => { const s = createServer().once("error", bad).listen(0, "127.0.0.1", () => { const p = (s.address() as any).port; s.close(() => ok(p)); }); });
      if (this.now !== "loading") throw new SpeechError("Unloaded.", 503);
      this.key = randomBytes(18).toString("hex"); this.url = `http://127.0.0.1:${port}`;
      const child = Bun.spawn([...this.o.server, "--host", "127.0.0.1", "--port", `${port}`], { stdin: "ignore", stdout: "ignore", stderr: "ignore", windowsHide: true, cwd: tmpdir(), env: { ...small(), LLAMA_API_KEY: this.key } });
      this.child = child;
      if (this.o.pid) writeFileSync(this.o.pid, `${child.pid}`);
      child.exited.then(() => { if (this.child === child) this.end(this.now === "ready" ? "off" : "failed", "The speech model stopped."); });
      while (Date.now() - began < 90_000) {
        if (this.child !== child) throw new SpeechError(this.why || "The speech model stopped.", 503);
        try { if ((await fetch(`${this.url}/health`, { signal: AbortSignal.timeout(2_000) })).ok && this.child === child) { // not unloaded meanwhile
          this.now = "ready"; console.log(`${new Date().toISOString()} speech loaded ${Date.now() - began}ms`); this.touch(); return;
        } } catch {}
        await Bun.sleep(100);
      }
      throw new SpeechError("The speech model took too long to load.", 503);
    } catch (e) {
      const known = e instanceof SpeechError ? e : new SpeechError("The speech model could not be started.", 503);
      if (this.now === "loading") this.end("failed", known.message);
      throw known;
    }
  }

  private end(state: State, why: string) {
    const c = this.child; const was = this.now;
    this.child = undefined; this.now = state; this.why = why; if (state === "failed") this.failed = Date.now(); clearTimeout(this.rest);
    c?.kill();
    if (this.o.pid) rmSync(this.o.pid, { force: true });
    if (was === "ready") console.log(`${new Date().toISOString()} speech unloaded`);
  }
}
const PLACES = 4;
const SHORT = 19_200; // bytes: 0.6 seconds
/** Other programs get none of the relay's keys, and start away from its .env. */
const small = () => Object.fromEntries(["PATH", "Path", "SystemRoot", "SYSTEMROOT", "TEMP", "TMP", "USERPROFILE", "LOCALAPPDATA", "APPDATA", "ProgramData", "PROGRAMDATA"].flatMap((k) => (process.env[k] ? [[k, process.env[k]!]] : [])));

/** The real thing, in [folder]. */
export const real = (folder: string): Options => {
  const model = `${folder}/Qwen3-ASR-1.7B-Q8_0.gguf`, ears = `${folder}/mmproj-Qwen3-ASR-1.7B-BF16.gguf`, exe = `${folder}/llama/llama-server.exe`;
  return { files: [exe, model, ears], ffmpeg: process.env.FFMPEG ?? Bun.which("ffmpeg") ?? "ffmpeg", pid: `${folder}/llama.pid`, needs: 5_000, idle: Number(process.env.SPEECH_IDLE ?? 600) * 1000,
    // Its own sleep is a second safety: a relay that is killed cannot end it any more.
    server: [exe, "-m", model, "--mmproj", ears, "-ngl", "99", "-np", `${PLACES}`, "-c", `${2048 * PLACES}`, "--offline", "--no-webui", "--no-slots", "--cache-ram", "0", "--sleep-idle-seconds", "900", "--log-disable"] };
};
