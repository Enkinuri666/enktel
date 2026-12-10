# EnkTel TV and phone app — design: Broadcast

Broadcast is the default look for anyone who has not picked a theme. It replaces Frost as that default. The other palettes stay in Settings ▸ Appearance ▸ Theme, and look exactly as before.

## Idea

Calm and content-first. The frame is a near-black neutral page with solid panels; colour comes from posters, channel logos and live scores. One cyan-blue accent, taken from the wolf logo's ring, marks focus and primary actions. Red is only for LIVE, recording and errors.

## Colour (`PaletteBroadcast` in `ui/theme/Theme.kt`)

| token | value | use |
|---|---|---|
| bg | `#07090C` | page |
| surface | `#11151B` | cards, rail, tab bar, panels |
| surfaceHigh | `#1A2029` | focused card, selected rail row, logo-less plates |
| border | `#2A323E` | hairlines |
| text | `#F3F5F8` | primary text |
| textDim | `#A3ACB9` | secondary text |
| textFaint | `#6B7480` | metadata |
| primary | `#2EC4FF` | focus ring, primary action, progress |
| primaryDeep | `#1593CC` | pressed, second stop of the brand sweep |
| secondary | `#8B7BFF` | sparing second accent (the logo's IPTV badge) |
| live | `#FF3B4E` | LIVE, recording, errors |
| ok / warn | `#2DD4A3` / `#FBBF24` | status |

All values pass `PaletteContrastTest`. The brand gradient is the accent alone (`#2EC4FF` → `#1593CC`), drawn only where a sweep already exists (splash, hero scrim, the rail's selection stripe).

## Type (`ui/theme/Type.kt`)

- **Barlow Condensed** (SemiBold, Bold): `EnktelType.display` and `headline`, screen titles, scorelines and the channel-number entry. Exposed as `EnktelDisplayFamily` for one-off numbers.
- **Inter** (Regular, Medium, SemiBold, Bold): every other role, and every `Text` that names no style (via `EnktelBrandTypography`).
- Sizes and roles are unchanged. Both faces are SIL OFL; licences in `androidtv/licenses/`.
- Only palettes with `brandType = true` use them. The older palettes keep the system font.

## Shape and spacing

Unchanged: `EnktelRadius` and `EnktelSpacing` (4 dp rhythm). Cards `md`/`lg`, sheets `xl`, chips pill.

## Surfaces

Palettes with `solid = true` draw:

- **Panels on the page** (`frostedGlass`): an opaque `surface` card with a `border` hairline. Panels over video pass `overVideo = true` and keep their glass.
- **TV nav rail:** a full-height opaque column with one hairline. The selected row is `surfaceHigh`.
- **Phone tab bar:** a flush opaque bar with a hairline above it, not a floating pill.
- **Home category tiles:** neutral cards. The category hue stays on the icon and its disc. Focus is the accent ring.
- **Logo and poster placeholders** (`Monogram`): a `surfaceHigh` plate with initials in the display face and a short bar in the name's hue.

## Screens

Under Broadcast only; every other palette keeps its old layout.

- **More:** two groups under plain headings, "Find something to watch" and "Your library", instead of one grid.
- **TV guide:** 50 dp rows instead of 56, a 184 dp channel column instead of 210, and unpicked category groups in `textDim`.
- **Sign-in on a television:** opens on the phone code. Typing with the remote is a button underneath it. The form's logo is smaller. Phones still open on the form.
- **Search:** the scopes are chips with their counts, and a scope with no results is left out.

## Focus

3 dp accent ring, 16 dp glow at 45 %, scale 1.05. Same on every focusable.

## Not changed by Broadcast

Features, navigation, D-pad and remote behaviour, voice, deep links, the player's glass chrome, the sign-in backdrop, the EPG genre colours and every other palette.
