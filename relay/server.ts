// CanDo home relay. Run: bun relay/server.ts   (from relay/, so Bun reads relay/.env)
// The phone reaches this over Tailscale; it adds the API key and forwards one chat request.
import { networkInterfaces } from "node:os";
import { randomBytes, timingSafeEqual } from "node:crypto";
import { appendFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { real, Speech, SpeechError } from "./speech";
import { Listener, transcribe } from "./listen";

const env = process.env;
const here = fileURLToPath(new URL(".", import.meta.url)).replaceAll("\\", "/");
let TOKEN = env.RELAY_TOKEN ?? "";
if (!TOKEN) {
  // First run: make a token and keep it.
  TOKEN = randomBytes(12).toString("hex");
  appendFileSync(`${here}.env`, `\nRELAY_TOKEN=${TOKEN}\n`);
  console.log("Created a relay token. Type RELAY_TOKEN from relay/.env into CanDo on the phone."); // not the token itself: this goes into a log
}
if (TOKEN.length < 24) throw new Error("RELAY_TOKEN must be 24 characters or more");
const CAP = Number(env.DAILY_TOKEN_CAP ?? 300_000);
const MAX_BODY = 2_000_000;
const USAGE = env.USAGE_FILE ?? `${here}usage.json`;

const providers: Record<string, { url: string; key?: string; model: string; extra: object }> = {
  deepseek: {
    url: env.DEEPSEEK_URL ?? "https://api.deepseek.com/chat/completions",
    key: env.DEEPSEEK_API_KEY,
    model: env.DEEPSEEK_MODEL ?? "deepseek-flash",
    extra: { thinking: { type: "disabled" } }, // on by default, and billed as output
  },
  gemini: {
    url: env.GEMINI_URL ?? "https://generativelanguage.googleapis.com/v1beta/models",
    key: env.GEMINI_API_KEY,
    model: env.GEMINI_MODEL ?? "gemini-3.1-flash-lite",
    extra: {},
  },
};

// Gemini's OpenAI-style endpoint ignores image detail and bills about 1,075 tokens a picture.
// Its own API honours low resolution: about 250. So translate the request and the reply.
function toGemini(b: any) {
  const system = b.messages.filter((m: any) => m.role === "system").map((m: any) => ({ text: String(m.content) }));
  let low = false;
  const contents = b.messages.filter((m: any) => m.role !== "system").map((m: any) => ({
    role: m.role === "assistant" ? "model" : "user",
    parts: (typeof m.content === "string" ? [{ type: "text", text: m.content }] : m.content).map((p: any) => {
      if (p.type !== "image_url") return { text: String(p.text) };
      const [, mimeType, data] = /^data:(image\/\w+);base64,(.+)$/s.exec(p.image_url?.url ?? "") ?? [];
      if (!data) throw new Error("picture must be a data URI");
      low ||= p.image_url.detail === "low";
      return { inlineData: { mimeType, data } };
    }),
  }));
  return {
    ...(system.length ? { systemInstruction: { parts: system } } : {}),
    contents,
    generationConfig: {
      maxOutputTokens: b.max_tokens, temperature: b.temperature, thinkingConfig: { thinkingLevel: "minimal" },
      ...(b.response_format ? { responseMimeType: "application/json" } : {}),
      ...(low ? { mediaResolution: "MEDIA_RESOLUTION_LOW" } : {}),
    },
  };
}
function fromGemini(j: any) {
  const u = j.usageMetadata ?? {};
  return {
    choices: [{ message: { content: (j.candidates?.[0]?.content?.parts ?? []).map((p: any) => p.text ?? "").join("") } }],
    usage: { prompt_tokens: u.promptTokenCount ?? 0, completion_tokens: (u.totalTokenCount ?? 0) - (u.promptTokenCount ?? 0), total_tokens: u.totalTokenCount ?? 0 },
  };
}

const LIVE = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent";

const today = () => new Date().toISOString().slice(0, 10);
type Usage = { day: string; tokens: number; calls: number };
let usage: Usage = { day: today(), tokens: 0, calls: 0 };
try { usage = await Bun.file(USAGE).json(); } catch {}
const current = () => (usage.day === today() ? usage : (usage = { day: today(), tokens: 0, calls: 0 }));

const digest = (s: string) => new Bun.CryptoHasher("sha256").update(s).digest();
const authorised = (req: Request) =>
  timingSafeEqual(digest(req.headers.get("authorization") ?? ""), digest(`Bearer ${TOKEN}`));

// Tailscale hands out 100.64.0.0/10. Never listen on the LAN or the internet by accident.
const tailnet = () => Object.values(networkInterfaces()).flat().find((i) => {
  const [a, b] = (i?.address ?? "").split(".").map(Number);
  return i?.family === "IPv4" && a === 100 && b >= 64 && b <= 127;
})?.address;
let hostname = env.HOST ?? tailnet();
if (!hostname) console.log("Waiting for Tailscale...");
while (!hostname) { await Bun.sleep(3000); hostname = tailnet(); } // at boot we can start before it

const fail = (status: number, message: string) => Response.json({ error: { message } }, { status });

const spend = (tokens: number) => { const c = current(); c.calls++; c.tokens += tokens; return Bun.write(USAGE, JSON.stringify(c)); };

const server = Bun.serve<{ ear?: Listener }>({
  hostname,
  port: Number(env.PORT ?? 8787),
  maxRequestBodySize: MAX_BODY,
  idleTimeout: 60,
  // Talk: sound comes in while somebody speaks, and their words go back as they are heard. No sound is kept.
  websocket: {
    maxPayloadLength: 64_000,
    idleTimeout: 30,
    open(ws) {
      const began = Date.now(); let used = 0;
      ws.data.ear = new Listener(env.GEMINI_LIVE_URL ?? LIVE, providers.gemini.key!, env.LISTEN_MODEL ?? "gemini-transcribe-live-1", transcribe(providers.gemini.url, providers.gemini.key!), (m) => ws.send(JSON.stringify(m)),
        (n) => { used += n; spend(n).catch(() => {}); }, () => {
        console.log(`${new Date().toISOString()} listen ${used} tokens ${Date.now() - began}ms`);
        ws.close();
      });
    },
    message(ws, m) { ws.data.ear?.take(m); },
    close(ws) { ws.data.ear?.stop(); },
  },
  async fetch(req, server) {
    if (!authorised(req)) return fail(401, "Wrong relay token");
    const path = new URL(req.url).pathname;
    if (path === "/listen") {
      if (!providers.gemini.key) return fail(503, "gemini has no API key on the relay");
      if (current().tokens >= CAP) return fail(429, "Relay daily token cap reached");
      return server.upgrade(req, { data: {} }) ? undefined : fail(400, "This needs a WebSocket");
    }
    if (path === "/health")
      return Response.json({ ok: true, providers: Object.keys(providers).filter((p) => providers[p].key), usage: current(), cap: CAP, speech: speech.status, listen: !!providers.gemini.key && current().tokens < CAP });
    if (path === "/speech" && req.method === "POST") {
      const { load } = await req.json().catch(() => ({})) as any;
      if (load) speech.load().catch(() => {}); else speech.unload(); // answers at once; /health tells when it is ready
      return Response.json({ speech: speech.status });
    }
    if (path === "/hear" && req.method === "POST") {
      const sound = new Uint8Array(await req.arrayBuffer());
      if (!sound.length || sound.length > 600_000) return fail(400, "A piece of sound must be under 600 KB");
      let before = "";
      try { before = decodeURIComponent(req.headers.get("x-before") ?? "").slice(0, 300); } catch {}
      server.timeout(req, 150); // the model may have to load first
      const began = Date.now();
      try {
        const heard = await speech.hear(sound, before);
        console.log(`${new Date().toISOString()} speech 200 ${Math.round(sound.length / 1000)}KB ${Date.now() - began}ms`);
        return Response.json(heard);
      } catch (e) { return e instanceof SpeechError ? fail(e.status, e.message) : fail(502, "Speech failed"); }
    }
    if (path !== "/chat" || req.method !== "POST") return fail(404, "Not found");

    const name = req.headers.get("x-provider") ?? "deepseek";
    const p = Object.hasOwn(providers, name) ? providers[name] : undefined;
    if (!p?.key) return fail(503, `${name} has no API key on the relay`);
    if (current().tokens >= CAP) return fail(429, "Relay daily token cap reached");

    let input: any;
    try { input = await req.json(); } catch { return fail(400, "Bad JSON"); }
    if (!Array.isArray(input?.messages)) return fail(400, "messages missing");
    const body = {
      model: p.model,
      messages: input.messages,
      max_tokens: Math.min(Number(input.max_tokens) || 400, 2000),
      temperature: 0.2,
      ...(input.response_format ? { response_format: input.response_format } : {}),
      ...p.extra,
    };
    const gemini = name === "gemini";
    let payload: string;
    try { payload = JSON.stringify(gemini ? toGemini(body) : body); } catch (e) { return fail(400, String((e as Error).message)); }
    const started = Date.now();
    let res: Response;
    try {
      res = await fetch(gemini ? `${p.url}/${p.model}:generateContent` : p.url, {
        method: "POST",
        headers: { "content-type": "application/json", ...(gemini ? { "x-goog-api-key": p.key } : { authorization: `Bearer ${p.key}` }) },
        body: payload,
        signal: AbortSignal.timeout(9_000 + body.max_tokens * 12),
      });
    } catch { return fail(502, `${name} was too slow or could not be reached from home`); }
    let text = await res.text();
    if (gemini && res.ok) try { text = JSON.stringify(fromGemini(JSON.parse(text))); } catch { return fail(502, "Unreadable reply from gemini"); }
    let u: any = {};
    try { u = JSON.parse(text).usage ?? {}; } catch {}
    await spend(u.total_tokens ?? 0);
    // Counts only. Screen content is never logged.
    console.log(`${new Date().toISOString()} ${name} ${res.status} in=${u.prompt_tokens ?? "?"} out=${u.completion_tokens ?? "?"} ${Date.now() - started}ms`);
    // An upstream 401 is the relay's problem, not the phone's token.
    return new Response(text, { status: res.status === 401 ? 503 : res.status, headers: { "content-type": "application/json" } });
  },
});
// The recorder's speech model; see speech/setup.ps1. Without it everything else works as before.
// Made after the port is ours: it ends the speech process of a relay that was killed, not of one that is running.
const speech = new Speech(env.SPEECH_COMMAND ? { server: env.SPEECH_COMMAND.split("|"), files: [] } : real(`${here}speech`));
for (const s of ["SIGINT", "SIGTERM", "SIGHUP"] as const) process.on(s, () => { speech.unload(); process.exit(0); });
console.log(`CanDo relay on http://${server.hostname}:${server.port} (cap ${CAP} tokens/day)`);
