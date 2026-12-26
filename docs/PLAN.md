# Plan

## Three stages

**Stage 1: works on one phone (done).** Voice, screen reading, tasks with confirmation, WhatsApp and SMS, fact-checks, saved videos with research, reminders, check-ins, scam check, teaching mode.

**Stage 2: proven (this version, part done).**

- [x] Every change tested on a real Android system, versions 11 and 14, in an emulator
- [x] Speed measured on the phone itself, and shown to the user
- [x] Saved videos looked at, not only their captions: three pictures, about a second and a half apart
- [x] One download to install
- [ ] Tuned on real phones and real TikTok
- [ ] Tested with blind users alongside TalkBack
- [ ] Languages. The model is told to answer in the user's language, but quick requests and Bodi's own phrases are English only

**Next, in order of what the [research](RESEARCH.md#where-this-is-heading) supports**

1. Papers and letters: point the camera at a bill or form and hear what it says, what it wants and by when.
2. Routines: "when I say good morning, read what I missed, the weather and my reminders".
3. A caregiver's view, agreed to by both people, for someone new to phones.
4. Glasses: hear and speak through any Bluetooth glasses first, then the camera on Ray-Ban Meta.

**Stage 3: a product.** Accessibility-tool review and Play listing, a hosted option so nobody needs an AI key, a caregiver mode, and app partnerships through Android's AppFunctions.

## How it gets fast

Every trip to a model costs hundreds of milliseconds or more, so the design is about not making the trip.

| Layer | Used for | Trips to a model |
|---|---|---|
| Reflexes | "Go back", "message Ada…", "save this", "read the screen" | 0 |
| Learned routes | Anything that worked before, even with a different name or search | 0 |
| Batched steps | New tasks: up to eight steps per reply, each re-checked on the live screen | few |
| Screen as text | Seeing the screen without uploading a picture | – |
| Cached prompts, warm connection | Every remaining trip | – |

**Targets, not results.** Reflex to action under 100 ms. New task: first action under 1.5 s. OpenAI reports about two minutes per task on a desktop benchmark; there is no shared benchmark for phones, so "faster than Skydive" is a goal until it is measured side by side on a real device.

### Measured so far

Quick requests on GitHub's emulators, which are slower than most phones. Time is from the end of the request; the range over two runs each on Android 11 and 14, 26 December 2026.

| Request | Bodi acts after | Result on screen after |
|---|---|---|
| "Open settings" | 1 to 48 ms | 1.8 to 5.0 s, mostly the app starting |
| "Tap connected devices" | 164 to 332 ms (Android 14 only) | – |
| "Read the screen" | – | 0.3 to 1.2 s |

A reminder set for one minute later arrived 13 to 32 ms late. Opening an app beats the 100 ms target; finding and tapping a button does not yet, there. New tasks, which need a model, have not been measured.

## Safety rules, enforced in code

1. Sending, posting, paying, deleting and calling need a clear "yes". Silence is a no.
2. The check looks at the real button, never at the model's description of it.
3. After a yes, the screen is checked again. If the message or person changed, nothing is pressed.
4. Passwords are never captured. Banking screens are never sent to a model or operated.
5. Permission screens and Bodi's own settings are off limits to Bodi.
6. Words on screen can never pose as the user's words.
7. A verdict links only to pages the search really returned.

## Decisions

- **Claude Haiku 5.5 drives the phone, Claude Opus 5.6 researches.** One is picked for speed and cost, the other for judgement. Both can be changed in settings.
- **People bring the AI they have.** Gemini, OpenAI and OpenRouter share one format but differ where it matters: Gemini rejects a second step without its signature, OpenAI takes tools only with reasoning off, and OpenRouter wants its reasoning back. Each difference has a test.
- **Not declared as an accessibility tool yet.** The flag is a promise to users and to Google. It comes after testing with disabled people, in stage 3.
- **No accounts and no Bodi server.** Data stays on the phone, apart from what goes to the AI service the user chose.
