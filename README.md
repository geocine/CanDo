<p align="center">
  <img src="docs/logo.svg" width="200" alt="A panda shading its eyes to look, inside a speech bubble" />
</p>
<h1 align="center">CanDo 看懂</h1>
<p align="center"><b>Use Chinese apps and menus on your Android phone, in English.</b><br />看懂 (kàn dǒng) means to look and understand.</p>
<p align="center">
  <img src="docs/demo.gif" width="320" alt="Tapping the panda bubble turns a Chinese food delivery screen into English, then CanDo's Talk page turns an English question into Chinese and the answer back into English" />
</p>

- **Tap the bubble:** English over the Chinese in any app, on the phone, free. Tap it again to go back
- **Hold the bubble:** swipe to Talk, Quick reply, Camera, Screenshot, Settings or live labels while you scroll. Choose what is there in **Settings**
- **Ask:** talk with it about the whole screen, or circle one thing. Get the Chinese to type into a search box or a note, copy it and paste it. Say or type a question, find out what something is, or what to tap next, with a red ring on the real app
- **Menus and signs:** photograph a menu for dishes, prices and what the restaurant marks as popular, then show the waiter an order card in Chinese
- **Order card:** when WeChat ordering does not work, put the WeChat screen, the menu or up to 6 pictures on one card. Crop them, circle the dishes, and the Chinese under them asks the staff to order for you and how you can pay. Hold it up, or save it as a picture, ready to show without internet. Hold the bubble and choose **Order** to add the screen you are on
- **Chat replies:** in WhatsApp, WeChat and others, hold the bubble and choose **Reply** to see the chat in English with suggested answers under it, or say or type what you want in English, then copy the Chinese and paste it. Without internet, the AI on the phone suggests simple yes, no or choice answers, and ready-made ones cover the rest
- **Talk:** your words appear as you speak. Correct them if needed, press **Send**, and hold out the Chinese or press the speaker to say it. Your English is hidden so they only see Chinese; the eye shows it on every message, and is remembered. Copy a message with its copy button, or hold any sentence. Their Chinese appears live too and comes back in English at once. Online, Gemini can listen, even in a noisy street. Online, AI words it the way a local would. Without internet, the phone does it. A greeting in Chinese explains it to the other person: hold it out, or tap it to say it. Stopping to think is fine: it waits for 4 seconds of quiet, or tap to end at once. The gear changes that, and chooses whether translations are said by themselves and whether Gemini listens
- **My phrases:** press the star on any sentence to keep it, or add your own by voice or typing. Change, reorder or remove them. They work without internet, and Talk uses your wording when you say one
- **Recorder:** record a guide or an announcement, or open a voice message or a video, and read it in English while they speak or later. Your home PC hears it, even on a noisy street
- **English over videos:** choose **Phone sound** in the recorder and play a video in another app. The English appears over it about 3 seconds after each sentence, or translate it all later. Android asks each time, and some apps do not let their sound be recorded
- **My trip:** when you turn it on, it remembers everything you translate, so you can ask "which hotel had breakfast?" days later
- **Places:** see where you are as a Chinese address and copy it into Amap or show it to a driver. If you turn it on, it also keeps a diary of where you stopped
- **Text and screenshots:** pick a saved screenshot, even a long scrolling one, or paste, share or select text in another app
- **Emergency:** police, ambulance and fire numbers, ready-made Chinese sentences and a card for your hotel address, without internet
- **Easy to read:** zoom, larger text, labels you can drag out of the way
- **Offline AI:** an optional AI on the phone (Gemma 4, 2.5 GB) answers when there is no internet. It loads when needed and leaves memory by itself
- **Few tokens:** reading is free on the phone, and what was translated once is kept and shows at once. AI is for questions, replies, **Better translation** and natural Chinese, and it gets text instead of a screenshot where it can
- **Works from China:** DeepSeek directly, or DeepSeek and Gemini through your home PC over [Tailscale](https://tailscale.com)

It never taps or types in other apps.

## Install

On an Android 11 or newer phone (64-bit ARM): install [`CanDo.apk`](https://github.com/geocine/CanDo/releases/latest/download/CanDo.apk), open it and work down the page. Download the offline translation and Chinese speech **before you fly**: both come from Google, which is blocked in mainland China. A DeepSeek key is enough for AI answers.

If **CanDo is greyed out** under Accessibility: tap it there once and close the message, open the apps list (CanDo has a button for it), choose CanDo, tap **⋮**, then **Allow restricted settings**.

To also use your home PC, on Windows with [Bun](https://bun.sh) and Tailscale, put your keys in `relay/.env`:

```
DEEPSEEK_API_KEY=...
GEMINI_API_KEY=...
```

Then run `relay\install.ps1` once as administrator. It starts with Windows and listens only on Tailscale, port 8787. Enter that address and the `RELAY_TOKEN` it adds to `relay/.env` in the app, then tap **Save and test**.

The recorder needs speech recognition on that PC: an NVIDIA card with 5 GB free, [ffmpeg](https://ffmpeg.org), and one run of `relay\speech\setup.ps1`, which downloads about 3 GB. The model loads in about 3 seconds when a recording needs it and gives the memory back after 10 minutes without work.

## What leaves the phone

| Action | Sent | Tokens, about |
| --- | --- | --- |
| Translate, live labels | Nothing | 0 |
| Pasted Chinese, phrases, voice typing | Nothing. Speech is recognised on the phone | 0 |
| Chat reply | Up to 12 messages on the screen and what you want to say | 400 to 550 |
| Talk, unless you turn off **Use AI** in its settings | That sentence and the two before it | 170 |
| Talk with **Gemini listens in Talk** on | Both voices, while somebody speaks, through your home PC to Google | 4,000 a minute |
| Talk with **Gemini only** on | The same, and your Chinese once more to check it before it is spoken | 170 to 500 |
| Pasted English, unless **Use AI** is off | That text | 170 for three sentences |
| Better translation | Lines the phone was unsure of, once each | 200 |
| Recorder, with **Live translation** on or when you press **Translate** | The sound to your home PC only, its text to the AI | 50 per sentence |
| My trip | Your question and the notes that fit it | 500 to 1,500 |
| Places, when you press **Where am I?** or turn on **Find addresses** | The position to Google, for its address. With **Find addresses** on, a question like "where did we eat?" also sends your saved places to the AI | 0 for the address, about 45 for each place sent with a question |
| Money | A request for the day's bank rates to frankfurter.dev, when CanDo opens or shows a price and the last ones are 12 hours old. Never an amount | 0 |
| Ask a question | Screen text and positions | 800 to 1,400 |
| Explain a menu | Menu text and positions | 1,200 for 14 dishes |
| Look at picture | The above and a small crop | 1,150 |

Phone, ID, card and passport numbers and one-time codes are hidden first where the app recognises them. **Names, addresses and chat text are not.** Photos and screens stay in memory and are not saved, except on an order card: the one you are making is kept on the phone until you start a new one, and **Save picture** puts it with your photos. Nothing on it is sent, apart from your own sentence when AI translates it.

Kept on the phone only, until you delete it: translations, recordings and their text, and, when **Remember my trip** is on, the text of everything you translate, and your places when you turn on **Track where I stop** or **Add places to my notes**. Settings shows how much space each takes. Turn on **Use only this AI** and nothing goes to an AI online.

Tracking asks for a position every few minutes while you move and rests while you stay somewhere, so it needs no satellites all day. Android stops it after a restart of the phone: open CanDo once to go on. Times it missed are shown as not tracked.

Check prices before you pay: a "?" means the app is not sure which dish a price belongs to, and live labels on a moving banner can be one slide behind.

The recorder marks what it could not hear well instead of guessing. In our tests on real recordings it got 3 to 7 of 100 Chinese characters wrong, more with wind or several people talking at once. Tap a line to hear it again.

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
| `relay\speech\setup.ps1` | Download the speech model for the recorder |

Building needs JDK 17. **Back up the `signing` folder:** it is not in git, and without it you can't update the installed app.

<details>
<summary>Settings</summary>

For the home PC, in `relay/.env` or as environment variables. Restart it after a change.

| Variable | Default |
| --- | --- |
| `DEEPSEEK_API_KEY`, `GEMINI_API_KEY` | None. A provider without a key is skipped |
| `RELAY_TOKEN` | Made on the first run |
| `DAILY_TOKEN_CAP` | `300000` tokens a day |

DeepSeek goes first because it used about 8% fewer tokens in our tests, with the same 12 of 12 correct answers. Gemini is the backup. You can swap them in the app, or choose **Gemini only**, which uses the phone's own translation only when Gemini cannot be reached.

</details>

Uses [Silero VAD](https://github.com/snakers4/silero-vad) (MIT) to find speech, [Qwen3-ASR](https://huggingface.co/Qwen) (Apache 2.0) in [llama.cpp](https://github.com/ggml-org/llama.cpp) (MIT) to write it down, and [LiteRT-LM](https://github.com/google-ai-edge/LiteRT-LM) (Apache 2.0) for the AI on the phone.

[MIT](LICENSE)
