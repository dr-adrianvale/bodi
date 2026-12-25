# Design

**Quiet until needed.** One drop of light on the screen. It becomes a pane of clear glass when there is something to say, and leaves by itself.

- **Glass is real.** Android's compositor blurs what is behind the card on the GPU. Without blur (older phones, battery saver) the tint darkens so text stays readable.
- **Nothing moves unless something is happening.** An idle orb draws nothing, so it uses no power.
- **One type family, few sizes, sentence case.** Text follows the user's own size setting. Buttons are at least 50 dp tall.
- **Colour means something.** White for the main action; green, amber and red only for verdicts, always with a word beside them.
- **Drawn in code.** The orb, glass and icon are vectors and gradients. The app ships no bitmap images.

| | |
|---|---|
| Ink | `#0A0B10` |
| Light | `#FFFFFF` → `#BFE9FF` → `#6C7BFF` → `#B06CFF` |
| Legit / caution / scam | `#7BE0A5` / `#FFD479` / `#FF8A80` |

## Image prompts for Gemini

The app needs no images to run. These are for the repository and, later, the store page. Save each file with the name given.

**1. `docs/images/hero.png`, 16:9, for the top of the README**

> Ultra-clean product photograph of a modern Android phone with thin black bezels, floating at a slight three-quarter angle against a deep near-black indigo background (#0A0B10 fading to #252B57). On the screen, a softly blurred full-screen vertical video of a sunlit street market. Over the lower third of the screen floats one pane of clear frosted glass with large rounded corners, a hairline bright rim and a soft highlight along its top edge. Above the glass at the right edge of the screen glows a small luminous sphere, white at its core, moving through pale sky blue and periwinkle (#6C7BFF) to violet (#B06CFF). Studio softbox lighting, gentle reflections, shallow depth of field, premium minimal advertising style, generous empty space on the left. No text, no letters, no logos, no watermark, no hands.

**2. `docs/images/orb.png`, 1:1, for social and store artwork**

> A single luminous sphere of liquid glass centred on a pure near-black background (#0A0B10). Bright white core slightly up and left of centre, moving smoothly through pale sky blue (#BFE9FF) and periwinkle (#6C7BFF) to a violet edge (#B06CFF). Subtle caustics inside, a thin crisp rim light, a very soft halo. Photorealistic 3D render, calm and precise, perfectly symmetrical framing with wide margins. No text, no face, no logo, no other objects.

**3. `docs/images/people.png`, 3:2, for the story section**

> Warm editorial photograph of a West African grandmother in her seventies sitting by a window in soft morning light, smiling gently as she holds an Android phone at chest height, its screen casting a faint periwinkle glow on her hands. Natural skin texture, elegant everyday clothes in deep indigo, uncluttered home, shallow depth of field, 50 mm lens look, dignified and joyful, not posed. Phone screen not readable. No text, no logos, no watermark.
