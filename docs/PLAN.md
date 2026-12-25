# Plan

## Three stages

**Stage 1: works on one phone (this version).** Voice, screen reading, tasks with confirmation, WhatsApp and SMS, fact-checks, saved videos with research, reminders, check-ins, scam check, teaching mode.

**Stage 2: proven with real people.** Tune on real phones and real TikTok. Measure speed against the targets below. Test with blind users alongside TalkBack. Add languages, starting with those the testers speak. Watch saved videos themselves, not only their captions and links.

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

## Safety rules, enforced in code

1. Sending, posting, paying, deleting and calling need a clear "yes". Silence is a no.
2. The check looks at the real button, never at the model's description of it.
3. After a yes, the screen is checked again. If the message or person changed, nothing is pressed.
4. Passwords are never captured. Banking screens are never sent to a model or operated.
5. Permission screens and Bodi's own settings are off limits to Bodi.
6. Words on screen can never pose as the user's words.
7. A verdict links only to pages the search really returned.

## Decisions

- **Claude Haiku 5.5 drives the phone, Claude Opus 5.6 researches.** One is picked for speed and cost, the other for judgement. Both can be changed in settings, and any OpenAI-style service works.
- **Not declared as an accessibility tool yet.** The flag is a promise to users and to Google. It comes after testing with disabled people, in stage 3.
- **No accounts and no Bodi server.** Data stays on the phone, apart from what goes to the AI service the user chose.
