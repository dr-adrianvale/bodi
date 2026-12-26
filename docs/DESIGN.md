# Design

**Loud words, quiet glass.** Very large, tight headlines on a near-black green, one bright colour, and clear glass for everything you touch. The lines behind are contours, like a map of hills.

- **Glass is real.** Android's compositor blurs what is behind the card on the GPU. Without blur (older phones, battery saver) the tint darkens so text stays readable.
- **Nothing moves unless something is happening.** An idle orb draws nothing, so it uses no power.
- **Two typefaces.** Bricolage Grotesque for headlines, Instrument Sans for the rest. Sentence case. Text follows the user's own size setting. Buttons are at least 48 dp tall.
- **Colour means something.** Volt for the main action and for Bodi itself. Green, amber and red only for verdicts, always with a word beside them.
- **Drawn in code.** The orb, contours, glass and icon are vectors and gradients. The app ships no bitmap images.

The boldness is inspired by [Lando Norris's site](https://www.awwwards.com/sites/lando-norris). Nothing is copied from it.

| | |
|---|---|
| Ink | `#0C0E09` |
| Paper | `#F5F4EE` |
| Volt | `#D3F84B` |
| Legit / caution / scam | `#7BE0A5` / `#FFD479` / `#FF8A80` |

## Image prompts for Gemini

The app needs no images to run. These are for the repository and, later, the store page. Save each file with the name given.

**1. `docs/images/hero.png`, 16:9, for the top of the README**

> Ultra-clean product photograph of a modern Android phone with thin black bezels, floating at a slight three-quarter angle against a deep near-black olive background (#0C0E09 fading to #1B1F15). On the screen, a softly blurred full-screen vertical video of a sunlit street market. Over the lower third of the screen floats one pane of clear frosted glass with large rounded corners, a hairline bright rim and a soft highlight along its top edge. Above the glass at the right edge of the screen glows a small luminous sphere, white at its core, moving through electric lime (#D3F84B) to deep olive (#2A3608). Studio softbox lighting, gentle reflections, shallow depth of field, premium minimal advertising style, generous empty space on the left. No text, no letters, no logos, no watermark, no hands.

**2. `docs/images/orb.png`, 1:1, for social and store artwork**

> A single luminous sphere of liquid glass centred on a pure near-black background (#0C0E09). Bright white core slightly up and left of centre, moving smoothly through pale lime (#F2FFBE) and electric lime (#D3F84B) to a deep olive edge (#2A3608). Subtle caustics inside, a thin crisp rim light, a very soft halo. Photorealistic 3D render, calm and precise, perfectly symmetrical framing with wide margins. No text, no face, no logo, no other objects.

**3. `docs/images/people.png`, 3:2, for the story section**

> Warm editorial photograph of a West African grandmother in her seventies sitting by a window in soft morning light, smiling gently as she holds an Android phone at chest height, its screen casting a faint lime glow on her hands. Natural skin texture, elegant everyday clothes in deep green, uncluttered home, shallow depth of field, 50 mm lens look, dignified and joyful, not posed. Phone screen not readable. No text, no logos, no watermark.
