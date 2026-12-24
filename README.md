<p align="center">
  <img src="docs/logo.svg" width="200" alt="A panda shading its eyes to look, inside a speech bubble" />
</p>
<h1 align="center">CanDo 看懂</h1>
<p align="center"><b>Use Chinese apps and menus on your Android phone, in English.</b><br />看懂 (kàn dǒng) means to look and understand.</p>
<p align="center">
  <img src="docs/demo.gif" width="320" alt="Tapping the panda bubble turns a Chinese food delivery screen into English, then CanDo's Talk page turns an English question into Chinese and the answer back into English" />
</p>

- **Tap the bubble:** English over the Chinese in any app, on the phone, free
- **Hold the bubble:** live labels while you scroll, also on the phone
- **Circle and ask:** say or type a question, find out what something is, or what to tap next, with a red ring on the real app
- **Menus and signs:** photograph a menu for dishes, prices and what the restaurant marks as popular, then show the waiter an order card in Chinese
- **Chat replies:** in WhatsApp, WeChat and others, say or type what you want in English, or ask for suggestions, then copy the Chinese and paste it
- **Talk:** speak English, they hear Chinese, and back again. Online, AI words it the way a local would. Without internet, the phone does it
- **Text and screenshots:** pick a saved screenshot, even a long scrolling one, or paste, share or select text in another app
- **Emergency:** police, ambulance and fire numbers, ready-made Chinese sentences and a card for your hotel address, without internet
- **Easy to read:** zoom, larger text, labels you can drag out of the way
- **Few tokens:** reading is free on the phone. AI is for questions, replies, **Better translation** and natural Chinese, and it gets text instead of a screenshot where it can
- **Works from China:** DeepSeek directly, or DeepSeek and Gemini through your home PC over [Tailscale](https://tailscale.com)

It never taps or types in other apps.

## Install

On an Android 11 or newer phone (64-bit ARM): install [`CanDo.apk`](https://github.com/geocine/CanDo/releases/latest/download/CanDo.apk), open it and work down the page. Download the offline translation and Chinese speech **before you fly**: both come from Google, which is blocked in mainland China. A DeepSeek key is enough for AI answers.

To also use your home PC, on Windows with [Bun](https://bun.sh) and Tailscale, put your keys in `relay/.env`:

```
DEEPSEEK_API_KEY=...
GEMINI_API_KEY=...
```

Then run `relay\install.ps1` once as administrator. It starts with Windows and listens only on Tailscale, port 8787. Enter that address and the `RELAY_TOKEN` it adds to `relay/.env` in the app, then tap **Save and test**.

## What leaves the phone

| Action | Sent | Tokens, about |
| --- | --- | --- |
| Translate, live labels | Nothing | 0 |
| Pasted Chinese, phrases, voice typing | Nothing. Speech is recognised on the phone | 0 |
| Chat reply | Up to 12 messages on the screen and what you want to say | 400 to 550 |
| Talk, unless you turn off **Use AI** there | That sentence and the two before it | 170 |
| Pasted English, unless **Use AI** is off | That text | 170 for three sentences |
| Better translation | Lines the phone was unsure of, once each | 200 |
| Ask a question | Screen text and positions | 800 to 1,400 |
| Explain a menu | Menu text and positions | 1,200 for 14 dishes |
| Look at picture | The above and a small crop | 1,150 |

Phone, ID, card and passport numbers and one-time codes are hidden first where the app recognises them. **Names, addresses and chat text are not.** Photos and screens stay in memory and are not saved.

Check prices before you pay: a "?" means the app is not sure which dish a price belongs to, and live labels on a moving banner can be one slide behind.

Offline translation and speech make mistakes. When the phone is unsure about a "not" or a number it asks which you meant, and it shows what the Chinese says when translated back. Check that before anything important. Voice needs Android 13 or newer to check and download Chinese speech; typing works on any.

If an app won't open while the bubble is on, turn it off, take a screenshot and share it to CanDo.

## Commands

| Command | |
| --- | --- |
| `gradlew :app:assembleRelease -Pphone` | Build the signed app |
| `gradlew :app:testDebugUnitTest` | Test the app |
| `cd verify`, then `lean Bands.lean` and `lean --run Numbers.lean ../app/build/verify/spelled.tsv` | Prove the number and screenshot logic in [Lean](https://lean-lang.org), and compare it with the app. Run the app tests first |
| `bun test relay` | Test the home PC part |
| `relay\start.cmd` | Run the home PC part by hand |

Building needs JDK 17. **Back up the `signing` folder:** it is not in git, and without it you can't update the installed app.

<details>
<summary>Settings</summary>

For the home PC, in `relay/.env` or as environment variables. Restart it after a change.

| Variable | Default |
| --- | --- |
| `DEEPSEEK_API_KEY`, `GEMINI_API_KEY` | None. A provider without a key is skipped |
| `RELAY_TOKEN` | Made on the first run |
| `DAILY_TOKEN_CAP` | `300000` tokens a day |

DeepSeek goes first because it used about 8% fewer tokens in our tests, with the same 12 of 12 correct answers. Gemini is the backup. You can swap them in the app.

</details>

[MIT](LICENSE)
