# Is Bodi worth building?

**Yes, as an accessibility-first companion. No, as a general "AI that taps your phone".** Research done 24–25 December 2026.

Figures come from search summaries of the linked pages; most pages could not be opened directly from the build environment. Check a source before quoting it publicly.

## The problems are real

| Problem | Evidence |
|---|---|
| People lose money to things they see on social media | US consumers reported **$2.1 billion** in losses to social media scams in 2025, about eight times the 2020 figure; $1.1 billion was investment scams ([FTC](https://www.ftc.gov/news-events/news/press-releases/2026/04/new-ftc-data-show-people-have-lost-billions-social-media-scams)) |
| Money advice on TikTok is often misleading | Studies range from 63% to 87%, but most were commissioned by companies in finance ([Fast Company](https://www.fastcompany.com/91015787/63-of-financial-advice-on-tiktok-is-misleading-one-study-found)) |
| Many people cannot see a phone well | At least **2.2 billion** people have a vision impairment ([WHO](https://www.who.int/news-room/fact-sheets/detail/blindness-and-visual-impairment)) |
| Screen readers fail when developers leave buttons unnamed | 23% of 8,901 Android apps lacked labels on more than 90% of their image buttons ([University of Washington](https://create.uw.edu/large-scale-analysis-finds-many-mobile-apps-are-inaccessible)) |

## Who else is there

| Product | What it does | Where it leaves room |
|---|---|---|
| OpenAI Skydive | Streams the desktop for fast voice control | Mac only at launch; no Android version found ([OpenAI](https://openai.com/index/meet-skydive/)) |
| Gemini screen automation | Drives selected Android apps | Recent flagship phones, five countries, an approved list of apps ([tech-ish](https://tech-ish.com/2026/11/16/gemini-task-automation-galaxy-apps/)) |
| TalkBack | Reads the screen, describes images | Reads; does not do the task or teach it |
| Doubao phone assistant | General phone agent in China | **Shut down on 14 December 2026** after 155 apps refused it ([Caixin](https://www.caixinglobal.com/2026-12-14/bytedance-to-shut-down-doubao-phones-ai-agent-services-102515345.html)) |

## What could kill it

1. **Google Play.** Policy says apps must not use the accessibility API to "autonomously initiate, plan, and execute actions or decisions". Verified accessibility tools are exempt when that serves disabled people ([policy](https://support.google.com/googleplay/android-developer/answer/16558241), [guidance](https://support.google.com/googleplay/android-developer/answer/10964491)). A general agent would probably be rejected.
2. **Android 17 Advanced Protection**, which is optional, blocks accessibility access for apps that are not accessibility tools ([The Hacker News](https://thehackernews.com/2026/10/android-17-advanced-protection-locks.html)).
3. **Apps refusing.** This is what ended Doubao. Bodi acts only when asked, never touches banking apps, and confirms anything that matters.
4. **A wrong verdict.** Calling an honest person a scammer is harmful. Firm verdicts need two independent sources, and code enforces it.

## The position

> The companion for people the smartphone left behind, which everyone else also wants.

Blind people, older people and first-time users have the greatest need, the fewest alternatives and a route through Play's rules. The same features (hands-free control, fact-checking, saving) are useful to everyone. That is also the reputation worth earning: *built for the people others forgot, and faster because of it*.

## Where this is heading

Added 26 December 2026, from search summaries. The same caution applies.

| What is changing | What it means for Bodi |
|---|---|
| Google is building phone control into Android itself, through Gemini and [AppFunctions](https://smartscope.blog/en/blog/appfunctions-exposing-android-app-features-gemini-ai-agents-2026/) | Tapping buttons will not stay special. Trust, checking and care for people others skip can |
| Play's rule against autonomous agents now names automation tools and assistants as apps that [do not count as accessibility tools](https://support.google.com/googleplay/android-developer/answer/10964491) | Being truly built for disabled people is not only the mission. It is the only clear way into the store |
| Investors put about [$1.8 billion](https://dealroom.co/charts/personal-ai-agent-startups) into personal agents in 2026, up from $620 million in 2025 | There is money, and strong competition. No figures were found on whether people keep using or paying for them |
| A 2026 study found blind users finished tasks faster with [spoken summaries and commands](https://arxiv.org/html/2605.09803v1) than with TalkBack alone, but still hit gaps | The approach works. Testing with blind people is the most useful next step |
| Meta's [glasses toolkit](https://developers.meta.com/wearables/faq/) reached 1.0 with camera and microphone access, but it is unclear whether apps can be published yet | Possible for testing. Worth it once the phone version is loved |

**What makes a company of it is evidence, not more features:** people who still use Bodi after two weeks, and one group who would be upset to lose it.

## Before calling it a startup

Put it in front of ten people: at least four blind or low-vision, three over 65, three new to smartphones. Continue if six still use it after two weeks. Nothing in this document replaces that.
