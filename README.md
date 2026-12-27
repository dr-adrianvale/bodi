<img src="assets/banner.svg" alt="Bodi. Say it. It’s done." width="100%">

# Bodi

A companion for your phone. It reads what's on screen, explains it, checks what's true, and does things for you, by voice.

[![Build](https://github.com/dr-adrianvale/bodi/actions/workflows/build.yml/badge.svg)](https://github.com/dr-adrianvale/bodi/actions/workflows/build.yml)
![Android 10+](https://img.shields.io/badge/Android-10%2B-D3F84B)
![Kotlin](https://img.shields.io/badge/Kotlin-2.2-D3F84B)

Phones assume you can see them, read them, and already know how they work. Billions of people can't or don't. Bodi floats over any app as a small drop of light. Tap it and talk.

With a Gemini key it is a real conversation: Bodi listens, talks and works at the same time. Talk over it, change your mind halfway, or ask "can you hear me?" while it is busy.

| Say | What happens |
|---|---|
| "Hey Bodi" | Wakes it, and only for your voice. Stays on the phone, and has an off switch |
| "Open Ada's chat and read it to me" · "Leave this chat" | Goes into apps and presses, types, scrolls and reads like you would |
| "Open Claude, download the video, then post it on TikTok with the caption" | Long jobs across several apps. Bodi keeps its own notes, waits out slow downloads, and asks before anything is posted |
| "Open WhatsApp and text Ada, then open Snapchat…" | A spoken list is written down and worked through. Add to it while Bodi works |
| "What's the weather in Accra?" · "Look it up" | Searches the web and tells you, without opening a browser |
| "Watch this with me" · "Play this with me" | Sees games, videos and the camera as they change. On chess-like boards it names the squares and makes the moves. Too slow for games of quick reactions |
| "Carry on" | Picks a long job up again after a lost connection, a locked phone or a "stop" |
| "Is this true?" | A first impression at once, then an answer with sources |
| "Save this video" | Bookmarked with a reminder. Bodi looks at the video and its caption, and researches it while you get on with your day |
| "Is this a scam?" | Warning signs are spotted on the phone, and a link's website is checked for being suspiciously new |
| "What did I miss?" | Your waiting notifications, people first, without leaving the phone |
| "Message Ada saying I'm on my way" | Written in WhatsApp, sent when you say yes |
| "Send Ada a voice note" | Recorded in WhatsApp while you speak, sent when you say yes |
| "Check on Mum every week" | A nudge when it's been too long, and help with the words |
| "Remind me to take my pills every day at 8" | Comes back every day until you say stop |
| "Remember my mum is Abena" | Then "message my mum" just works. Bodi keeps only what you tell it, and you can see, change or delete all of it |
| "Read my messages" · "Call Mum" · "Answer" | Reads each message and sends your reply when you say yes. Makes, answers and ends calls |
| "Bodi, are you hearing this?" | Bodi is deaf to what your phone plays until you ask. Then it listens for a while, tells you what is said or whether it is true, and is deaf to it again |
| "I can't see the screen" | Voice only: Bodi says everything that happens. Go through any screen with "next", "press that", "spell that" and "type…" |
| "Read the screen" · "What can I do here?" | For when you can't see it, or it makes no sense |
| "Show me how to send a photo" | Points at each button and waits while *you* press it |
| "Set a timer for 10 minutes" · "Search YouTube for jollof rice" · "Torch on" | Done at once, with no AI key |
| "Bye for now" | Stops listening, finishes what it had begun, and leaves |
| Anything else | Works it out, and listens to you while it does |

<img src="assets/screens.webp" alt="Bodi on Android 14: its home screen, asking before it sends a text to Zainab in a live conversation, and its settings" width="100%">

> **Status: early.** Every change runs on Android 11 and 14 emulators as well as in unit tests. There, one conversation opens an app, presses a button in it, and sends a real text after a yes, with a stand-in for Gemini. Live conversation has not yet been used on a real phone with a real key. If something fails on yours, **Settings → Check Bodi** says which part. See the [plan](docs/PLAN.md).

## Fast, because it avoids asking

Most phone agents send a screenshot to a model for every tap. Bodi tries not to ask at all:

1. **Reflexes.** Common requests are understood on the phone, with no model and no network. An app starts opening before you finish the sentence.
2. **Muscle memory.** A task that worked once is replayed the next time, even with a different name or search.
3. **Several steps per reply.** For something new, the model plans ahead and each step is checked against the live screen.
4. **Text, not pictures.** The screen is sent as a short description.
5. **Its own eyes.** Games and videos can't be read as text. The phone compares small copies of the screen itself, and sends a picture only when something new is in it: at most 25 a minute, and none while nothing moves.

Ask "how fast are you?" and Bodi answers with timings from your own phone. [Measured so far](docs/PLAN.md#measured-so-far).

## Safe by construction

- Sending, paying, posting, deleting and calling need your yes. Silence means no. One exception, off until you turn it on in Settings: a message whose every word, and whose name, you have just said yourself.
- That check looks at the real button, not at what the model says about it, so a web page can't talk Bodi into anything.
- On a locked phone Bodi gives nothing away. It tells the time, sets timers and reminders, and answers a ringing phone, and that is all.
- A voice alone approves nothing. "Hey Bodi" decides who gets an answer, and sending or calling still needs a yes.
- Passwords are never read. Banking apps are never sent to a model or operated.
- One-time codes, card numbers and secret boxes are hidden before anything is sent, and a screen showing one is never photographed.
- Other sound is paused while Bodi waits for a yes. If something still plays, only the Yes button counts, so a voice in a video can't answer for you.
- "Legit" and "scam" need two independent sources. Without them, the answer is "unproven".

## Try it

1. On your phone, open the [latest release](https://github.com/dr-adrianvale/bodi/releases), download the `.apk` and open it. Android will ask you to allow installs from your browser.
2. Open Bodi and follow the checklist. If Android greys out the accessibility switch, go to **Settings → Apps → Bodi → ⋮ → Allow restricted settings**.
3. Allow **Alarms and reminders** when Bodi asks, so reminders arrive on the minute.
4. Connect an AI under **Think**. Bodi checks the key before saving it. Opening and searching apps, reading, messages, timers, reminders and scam checks work without one.

| Service | Cost | Checks facts with |
|---|---|---|
| [Claude](https://platform.claude.com/settings/keys) | Paid | Full web search |
| [Gemini](https://aistudio.google.com/apikey), needed for live conversation | Free plan with daily limits. Google may use what is sent on it to improve its products | Google Search if your plan allows, otherwise Wikipedia and world news |
| [OpenAI](https://platform.openai.com/api-keys) | Paid | Wikipedia and world news |
| [OpenRouter](https://openrouter.ai/settings/keys) | Free and paid models | Wikipedia and world news |
| Any OpenAI-style address | Up to you | Wikipedia and world news |

These are test builds: to move to a newer one you may have to uninstall first, which clears what Bodi has saved.

To build it yourself, with JDK 17+ and the Android SDK:

```sh
./gradlew :app:installDebug
./gradlew -PcoreOnly :core:test   # the brain's tests, no Android SDK needed
```

## How it's put together

```
core/   Pure Kotlin. Every decision Bodi makes, testable without a phone.
  screen/   turns an app's view tree into words, and finds the same button again
  reflex/   understands common requests and times
  agent/    the model loop, learned routes, teaching mode
  safety/   what may be pressed, what is private
  live/     the conversation: hearing, talking and working on one connection
  claims/   fact-checks, research, scam signs
  llm/      Claude, Gemini, OpenAI, OpenRouter and others, streaming
app/    Android. Screen access, voice, glass overlay, reminders.
```

## Roadmap

- **Version 3, under way:** testing with blind people, sharper voices, caregiver mode, Play Store.
- **Version 4, reserved:** computer, smart glasses, smartwatch, TV and smart home.

The [plan](docs/PLAN.md) has every step and how it will be judged.

[Research](docs/RESEARCH.md) · [Plan](docs/PLAN.md) · [Design](docs/DESIGN.md)

## Privacy

There is no Bodi server. During a live conversation with Gemini, what the microphone hears goes straight to Google with your key. It starts when you tap the orb or say "Hey Bodi", and ends when you say goodbye, tap the orb, or go quiet. What the phone itself plays is kept out of it as well as Bodi can, unless you ask it to listen. You can turn it off in Settings. While it lasts, pictures of what changes in games, videos, the camera and apps like Snapchat and Instagram go to Google too, never from banking or private apps. “Watch games and videos” in Settings turns that off. Short notes Bodi makes about your apps and how you like to be answered stay on the phone, can be deleted under Memory, and go along to your AI service. Your AI key is encrypted on the phone and sent only to the service it belongs to. Notes for an unfinished job stay on your phone, without codes or card numbers, and are deleted when it is done or after a day. What you save stays on your phone, and so does what you ask Bodi to remember, except that those facts go along with a request that needs your AI service. Passwords, codes and card numbers are refused. When something needs a model, the words on screen, and sometimes a picture, go to the AI service you chose. To check a fact without a full web search, Bodi sends search words to Wikipedia and, for news, [GDELT](https://www.gdeltproject.org), and to see how new a website is, its name to the public [domain registry](https://about.rdap.org). While "Hey Bodi" is on, the microphone is listened to on the phone, a second or two at a time, and nothing is saved or sent. Your voice is kept only as encrypted numbers. Notifications are read only when you ask what you missed or for your messages. Pictures of a saved video are deleted from the phone once it has been researched. Sound is turned into text on the phone and forgotten after two minutes.

## Thanks

Letters are set in [Bricolage Grotesque](https://github.com/ateliertriay/bricolage) and [Instrument Sans](https://github.com/Instrument/instrument-sans), both under the SIL Open Font License. [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) and its models find "Hey Bodi" and tell voices apart. The test voices come from [Piper](https://github.com/rhasspy/piper), trained on LibriTTS-R.
