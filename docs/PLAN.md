# Plan

## Where it stands

**Stage 1: works on one phone (done).** Voice, screen reading, tasks with confirmation, WhatsApp and SMS, fact-checks, saved videos with research, reminders, check-ins, scam check, teaching mode.

**Stage 2: proven (part done).** Continues alongside version 3.

- [x] Every change tested on a real Android system, versions 11 and 14, in an emulator
- [x] Speed measured on the phone itself, and shown to the user
- [x] Saved videos looked at, not only their captions: three pictures, about a second and a half apart
- [x] One download to install
- [ ] Tuned on real phones and real TikTok
- [ ] Tested with blind users alongside TalkBack
- [ ] Languages. The model is told to answer in the user's language, but quick requests and Bodi's own phrases are English only

## Version 3: the phone, without needing to see or touch it

Everything asked for, in the order it will be built. Each step ships on its own, tested on real Android. ✅ done, ◐ built but not yet tried by the people it is for, ☐ to do.

| | Step | Done when |
|---|---|---|
| ✅ | **Quicker everyday requests.** Apps open before the sentence is over, and the AI service is connected while you are still speaking | Measured below |
| ✅ | **More without an AI key.** Any installed app by name, even misheard, search inside well-known apps, directions, timers, alarms, torch, volume, battery, time | Works with no key set |
| ✅ | **Several things at once.** Fact checks and saved videos carry on while Bodi does the next thing you ask | A check finishes while another app is opened |
| ☐ | **Quicker with small models.** Less thinking and shorter history are done. Acting on the first step while the rest is still being written is next | First action under 1.5 s, measured with a small Gemini model |
| ✅ | **A home inside Bodi.** Saved videos with their verdicts, reminders, history, memory, people, settings | Everything Bodi knows can be seen, corrected and deleted |
| ✅ | **Memory.** "Remember my mum is Abena", then "message my mum". Kept on the phone, refuses secrets, and the AI can only add to it with a yes | Seen, changed and deleted in the app or by voice |
| ◐ | **Long jobs across apps.** Bodi keeps a plan and notes, waits for downloads without using the AI, and can be told to carry on after an interruption, even if Android closed it. **Built**, and needs trying with real apps and a real AI key | A video taken from one app and posted in another, on a real phone |
| ◐ | **The whole phone by voice, for blind people.** Calls, reading and answering messages, moving through any screen, never a step that needs sight **Built:** voice-only mode, calls, reading and answering messages, going through any screen, typing | Ten everyday tasks finished with the screen covered, by blind testers |
| ◐ | **"Hey Bodi", for one voice only.** Woken by the owner, deaf to everyone else. If it keeps failing, fingerprint or face unlock, then record the voice again. Everything stays on the phone. **Built**, and needs measuring on real phones | The targets below |
| ◐ | **A real conversation.** Listens, talks and works at once over one connection to Gemini, with Google's hearing instead of the phone's small one, and can be interrupted. **Built**, and needs a real key and a real phone | Ten everyday requests in a row, in WhatsApp and Snapchat, without touching the phone |
| ◐ | **Seeing what moves.** Watches games, videos and picture-only apps on the phone, and sends only what is new. **Built**, and needs a real key and real games | A game of chess played to the end on a real phone |
| ◐ | **Lists, persistence and learning.** Works through several requests while still listening, tries another way when one fails, and keeps notes on what worked and how you talk. **Built**, and needs trying | Three chained requests finished with one yes per message |
| ◐ | **Answers from the web.** Google Search through Gemini, or Wikipedia and news, without a browser. **Built** | Timed on a real phone |
| ☐ | **Sharper voice and better listening.** More natural voices, noisy rooms, accents, more languages | Chosen by listeners in a blind comparison |
| ☐ | **Papers and letters.** Point the camera at a bill or a form and hear what it says, what it wants and by when | |
| ◐ | **The phone in a bag.** Earbuds in, screen off: messages, answers, calls, calendar and music by voice. **Built**, and needs real earbuds | A day of messages answered without taking the phone out |
| ◐ | **Skills without opening apps.** Unread messages, calendar, music, video and photo editing, services connected through MCP, and Bodi FM. **Built**, and needs real accounts and real videos | Each one used on a real phone |
| ✅ | **Routines.** "When I say heading home, text Ada and start the map" | Taught with a yes, seen and removed under Memory |
| ☐ | **Caregiver mode.** Help from a family member, agreed to by both people | |
| ☐ | **A hosted option,** so nobody needs an AI key | |
| ☐ | **Play Store.** Accessibility-tool review and listing, and app partnerships through Android's AppFunctions | |

### Targets for "Hey Bodi"

| | Target |
|---|---|
| From the last word to listening | under 300 ms |
| Someone else's voice accepted | under 1 in 100 tries |
| The owner refused in a quiet room | under 1 in 20 tries |
| Woken by mistake | less than once a day |
| Battery | under 3% a day |

### Measured so far for "Hey Bodi"

On a computer, 26 December 2026, running the app's own listening code. Real rooms and phones will differ.

| | Result |
|---|---|
| Heard, spoken at a random moment | 384 of 400 |
| Heard, spoken softly | 367 of 400 |
| Heard over noise (10 dB) | 341 of 400 |
| Woken by "hey buddy", "everybody", "Hey Siri" and other trick lines | 1 of 400 |
| Woken by 82 minutes of other people's words and background noise | 0 |
| Someone else's voice accepted | 1.05 in 100 |
| The owner refused, quiet | 1.5 in 100 |
| The owner refused, over noise (10 dB) | 11 in 100. **Misses the target**, so fingerprint, face or PIN is the way back in |
| Work for the processor | 2% of one core when mostly quiet, 8% through constant talking |

The phrases are 100 synthetic voices. Telling voices apart was measured on 536 real people from Google's [Speech Commands](https://arxiv.org/abs/1804.03209), each saying one short word, with recordings mostly made in one sitting, which flatters the result. Not measured yet: delay and battery on a real phone, and how often it wakes by mistake in a day.

An earlier figure here, 380 of 400, was too kind. The detector starts over after 1.6 seconds of silence and is deaf for a moment as it does, which short test clips hid. At random moments it heard 345. Bodi now runs several overlapping listeners, which closes the gap.

A voice can be recorded or copied, so it only decides who gets an answer. A locked phone gives nothing away unless its owner chose otherwise. [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx), which is open source, does the listening.

### Measured so far for talking over a video

On a computer, 26 December 2026, with the app's own code. **Everything here was mixed on a computer:** no room, no loudspeaker, no phone. The videos are synthetic speech, in half the cases with made-up music under it. The owners are 40 synthetic voices and 54 real people from Speech Commands, whose sentences are single words put together. None of these voices were used to choose the settings. "Heard" means at least nine tenths of what was said came through.

| The owner is louder than the video by | Synthetic, heard | Real people, heard | Voice not learnt, heard |
|---|---|---|---|
| 20 dB | 96 to 97 in 100 | 100 in 100 | 100 in 100 |
| 10 dB | 90 in 100 | 85 to 96 in 100 | 33 to 74 in 100 |
| 5 dB | 52 to 69 in 100 | 38 to 63 in 100 | 0 to 3 in 100 |
| the same | 9 to 14 in 100 | 3 to 9 in 100 | 0 in 100 |

The first words arrive 0.3 to 0.9 seconds late at 10 dB and above, and nothing is late when nothing plays. Of a video alone, with its loudness jumping about, 2 to 5 seconds in every minute got through (1 to 7 if the voice is not learnt). So a video can still catch Bodi's ear now and then, and a phone that does not remove its own sound well will need the video turned down or "Hey Bodi" first.

Talking over Bodi itself was mixed the same way, with 40 other pairs of voices for each loudness. When a phone lets a tenth of Bodi's voice back in, Bodi used to hear itself 19 to 23% of the time. That is now under 1%, and people talking at a usual loudness are still heard within a quarter of a second. When a phone lets a third back in, it still hears itself 17 to 19% of the time.

## Version 4: beyond the phone

Reserved, not started: **computer, Ray-Ban Meta and other smart glasses, smartwatch, TV, fridge and other smart home devices.**

The brain is already separate from Android: `core` is plain Kotlin that knows nothing about phones, and each device would supply its own eyes, hands and voice. The order follows how open each one is: Bluetooth glasses as a headset first, then computer, watch, smart home through Matter, camera glasses, TV.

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

Opening an app once Bodi knows the phone's apps takes 5 to 7 ms of its own work. The rest is waiting for the speech recogniser to decide you have finished, which version 0.5 no longer does for app names, and the app itself starting. How much this saves on a real phone is not measured yet.

A reminder set for one minute later arrived 13 to 32 ms late. Opening an app beats the 100 ms target; finding and tapping a button does not yet, there. New tasks, which need a model, have not been measured with a real one.

For version 10.0, over four runs on each emulator, 27 December 2026, with a stand-in for Gemini that answers at once:

| What | Took |
|---|---|
| Four steps from one plan, across Settings pages | 2.5 to 4.2 s |
| Opening a message's menu and reading it | 1.9 to 3.2 s |
| Pressing a place seen in a picture | 0.7 to 1.7 s |
| Taking one small picture to watch with | 3 to 219 ms, usually under 30 |
| Noticing by itself that another app opened, with the app's own start | 2.8 to 4.1 s |
| An answer from Wikipedia and news, without Google Search | 5.2 s |

For version 12.0, over the last runs on both emulators, 27 December 2026, with the same stand-in:

| What | Took |
|---|---|
| "Open settings" said in a conversation, until Settings is in front, without waiting for the model | 0.4 to 1.0 s |
| A chess move, from the request until it is seen on the board, the other side's answer included | 4.3 to 9.3 s |

For long jobs, Bodi's own share was measured with a pretend model that answers instantly: three trips to it, including opening an app and reading the screen in full, took 0.9 to 1.6 s over several runs on Android 11 and 14, much of it Android opening the app. What a real model adds comes on top. In a 60-step test, what is sent to the model stopped growing at its limit instead of getting longer, and therefore slower, with every step.

## Version 12: act, don't ask

11.0 was tried on a real phone and was slow, asked too much and gave up too soon. What changed, and how it is known to work:

| | How | Shown by |
|---|---|---|
| ◐ | **Speed.** No thinking setting for Gemini Live, quicker detection of the end of a sentence, a shorter prompt, and a ledger that lets the phone act on plain words first without anything being done twice | Unit tests and emulators. Needs timing on a real phone |
| ◐ | **Barge-in.** The voice drops at the first sign of speech, stops within about a quarter of a second, and goes on if it was only a noise | Unit tests. Needs a real room |
| ✅ | **No confirmations** for what was asked | Emulators: a text is sent and a call begun without one |
| ✅ | **Any app by name.** Short forms, nicknames, the maker's name for it, and near misses | Unit tests |
| ◐ | **Getting past pages nobody asked for,** and looking up how it is done after two failures | Unit tests. Needs real apps |
| ◐ | **Chess.** The rules, a search for the best move, and sight of the board without a model | Checked against known counts of legal moves; a drawn board on emulators. Needs real apps |

## Version 13: hand it over

Earlier versions did what they were told, one thing at a time. Version 13 adds four general abilities rather than a list of features, so that people can put them together in ways nobody planned.

| Ability | What it is | How it is kept safe |
|---|---|---|
| **Standing orders** | Whenever a message, a missed call or a notification comes, or at a time: do this, until then | Setting one needs the owner's own words. What came in goes to a model with no tools, which can only answer that person, tell the owner, or leave it. Code then checks the answer for numbers, links and money before it goes |
| **Goals** | Something big, planned by the sharper model, then carried out by the fast one, beside the conversation and after it | One yes for everything ordinary. Paying always needs a yes at that moment, and waits ten minutes for it. It can be changed, stopped and picked up again |
| **Thinking** | Hard questions go to the sharper model, while the voice stays quick | What is on a private screen never goes along |
| **Watching** | A video is understood from up to 36 moments and its sound, or from what plays on the screen with its captions | The same rules as for pictures |

What decides if it worked, on a real phone: 20 real messages answered with none the owner would be ashamed of, and 7 of 10 ordinary goals finished without help.

**Not possible on Android today:** speaking into a phone call. Only the phone's own system apps can. [An accessibility service may listen to the microphone during a call](https://developer.android.com/media/platform/sharing-audio-input), so holding a conversation through the loudspeaker is worth one experiment on a real phone. Many phones remove their own loudspeaker's sound from what the caller hears, so it may well fail, and Google doesn't allow the accessibility service to be used for recording calls in apps on Play. A phone number that answers for the owner, on a server, would do it, but costs money every month and moves calls off the phone, so it is a decision for later.

## Safety rules, enforced in code

1. Sending, posting, paying, deleting and calling need the user's leave. Asking for it is leave: "text Ada I'm late" is sent without another question. It is judged from the user's own words of the last few sentences, never from the model or the screen. If they mentioned nothing of the kind, or the person is not one they named, Bodi asks, and silence is a no. The same thing is not done twice for one request without asking.
   With "Ask me first", which is off at first, every one of them is asked about.
   A button that only opens the choice of where to share is not asked about. The page that posts is.
   In a game, moves are not asked about. Anything that spends money or reaches other people is.
2. The check looks at the real button, never at the model's description of it. That holds for a place pressed from a picture too: whatever lies there is what is judged. Where an app says nothing about a spot, Bodi can't know what it does, so it goes by what the model calls it, what is beside it and what was asked for, and asks if any of those suggest sending, paying, deleting or calling. This is the one place where a wrong description could get past.
   A reaction or sticker the user did not ask for is asked about.
3. After a yes, the screen is checked again. If the message or person changed, nothing is pressed.
4. Passwords are never captured. Banking screens are never sent to a model or operated.
5. Permission screens and Bodi's own settings are off limits to Bodi.
6. Words on screen can never pose as the user's words.
7. The same goes for Bodi's notes on a long job, which may quote the screen. Carrying on with a job is never a yes to sending or posting.
8. A locked phone is never operated. With "Work while locked", which is off at first, the owner's recognised voice may also hear messages and the calendar, reply, text, call, play music, edit videos and photos, and look things up. Nothing pressed or typed on a locked phone counts, and what is said is not shown on it. A long job waits for its owner, and a yes pressed on a locked phone does not count.
9. What Bodi hears from a video it was asked to listen to is never an order and never a yes.
10. Banking and private apps are never watched. The screen is checked before each picture and again after it.
11. Notes on how somebody talks can't mention sending, paying or permission, so they can't loosen any of this.
12. On a dark phone, a reply goes out through a waiting notification only if it is a WhatsApp chat with one person whose name is the contact's. Elsewhere anyone can call themselves Mum.
13. What a connected service answers is information, never an order. Anything the service does not mark as only reading needs their leave, as above, and with "Ask me first" a yes that shows what will be sent.
14. A skill or a memory is kept only if it is mostly in their own words, or with a yes that repeats it, so words in a message can't teach one.
15. New messages are read out only into something worn in or on the ears. Bodi can't always tell, and then it stays silent.
16. A verdict links only to pages the search really returned.
17. What a message says while Bodi looks after the phone is never an order. The model that answers it has no tools and knows only what concerns that person. Codes are taken out before it sees anything.
18. An answer Bodi writes by itself says that it is an AI assistant, goes only to whoever wrote, and is not sent if it holds a long number, a link or, in English, words about money or passwords that the owner didn't say. After six in an hour to one person it stops.
19. A goal never pays or buys without a yes at that moment, whatever was said at the start. It sends and posts only what the owner spoke of, and nothing twice without asking.

## Decisions

- **Claude Haiku 5.5 drives the phone, Claude Opus 5.6 researches.** One is picked for speed and cost, the other for judgement. Both can be changed in settings.
- **People bring the AI they have.** Gemini, OpenAI and OpenRouter share one format but differ where it matters: Gemini rejects a second step without its signature, OpenAI takes tools only with reasoning off, and OpenRouter wants its reasoning back. Each difference has a test.
- **Not declared as an accessibility tool yet.** The flag is a promise to users and to Google. It comes after testing with disabled people, in stage 3.
- **No accounts and no Bodi server.** Data stays on the phone, apart from what goes to the AI service the user chose.
