# EnkTel TV and phone app — design: EnkTel 2

EnkTel 2 replaces Broadcast and the fifteen older palettes with one look, **Night**, and six variations of it in Settings ▸ Appearance. Anyone on an old palette is moved to the nearest new one (`LEGACY_PALETTE_IDS` in `ui/theme/Theme.kt`).

## Idea

One place for each thing. Before EnkTel 2 the same rows turned up on Home, Discover, More and Library under different names, Settings showed the account card and diagnostics buttons on every tab, and the menu had eleven entries with another eleven behind More. Now:

- **One menu**: Search, Home, Live TV, Guide, Sports, Movies, Series, Library, Settings (TV rail). Phones get Home, Live, Movies, Series, Sports, Library in the bar, with Search and Settings as round buttons at the top right of every main screen. There is no More sheet.
- **Sections have tabs**: Live TV is Channels · Guide · On now · Catch-up; Movies is Movies · Series · Platforms · Coming soon; Library is Watchlist · My lists · Downloads · Recordings. The strip is `SectionTabs` (`ui/ds/SectionTabs.kt`) and `SECTION_TABS` in `TvNavRail.kt` is the list. `NavMenuTest` checks every destination is reachable.
- **Each thing once**: Continue watching lives on Home and in Library; new titles on Home; platforms only on Platforms; a finished download once in Downloads.

## Colour (`PaletteNight`)

| token | value | use |
|---|---|---|
| bg | `#09090D` | page |
| surface | `#15151C` | cards, rows, bars |
| surfaceHigh | `#20202A` | buttons, chips, plates |
| border | `#33333F` | hairlines |
| text | `#F5F5F8` | primary text, selected chip and tab fill |
| textDim | `#A9A9B8` | secondary text |
| textFaint | `#71717F` | counts, metadata |
| primary | `#A796FF` | focus ring, progress, active state |
| secondary | `#2ED3F5` | second stop of the brand sweep |
| live | `#FF4D6D` | LIVE, recording, errors |
| ok / warn | `#34D399` / `#FBBF24` | status |

Selection is drawn in white with dark text (chips, tabs, bar), so the violet accent is kept for focus and progress. All palettes pass `PaletteContrastTest`.

## Type (`ui/theme/Type.kt`)

**Manrope** throughout (Regular to ExtraBold). Display and headline are ExtraBold with slightly tight tracking. SIL OFL; licence in `androidtv/licenses/`.

## Shape and focus

`EnktelRadius`: 4, 8, 12, 16, 24 dp, and pills for chips, tabs and buttons. `DesignTokensTest` fails on any other corner radius. Focus is a 3 dp accent ring with a soft glow, the same on every focusable.

## Building blocks (`ui/ds/`)

- `EnkTopBar`: screen title, one-line subtitle, round actions on the right.
- `EnkIconButton`, `EnkPill`, `LivePill`, `EnkProgress`, `EnkEmptyState`.
- `SettingsGroup`, `SettingsRow`, `SettingsSwitchRow`, `SettingsChoiceRow`, `SettingsInfoRow`: grouped-list settings.
- `SectionTabs`, `LiveSectionHeader`, `LibrarySectionHeader`, `MainScreenActions`.
- `PlayerAction` (players) and `EnkActionTile` (details pages): a round button with its name under it.

## Screens

- **Home**: hero, Continue watching, your channels on now, Sport today, Top 10, Balkan films and series, New films, New series, Because you watched, Top rated, By mood.
- **Live TV**: channel rows with logo, number, programme and time left; one chip row (Favourites, All, cleaned-up categories, Radio, Hidden). Opens on Favourites when there are any. Provider tags such as `|AU| ● AUSTRALIA` read as `Australia` (`ChannelFilters.categoryLabel`).
- **Movies and Series**: one chip row of categories, one row of sort plus a Filters button, search behind the header's button.
- **Details**: Play on its own, then Watchlist, Favourite, Trailer, Download, Share and IMDb as named round buttons.
- **Sports**: Live / Scores / Replays instead of one long page; My teams is a chip; multi-view is a button.
- **Search**: channels, matches and guide hits as rows, six at a time; films and series as posters.
- **Settings**: a list of ten areas (two panes on a TV); each opens one page. "Find a setting" searches them.
- **Players**: on a phone, a top bar (minimise, channel or title, cast, picture-in-picture) and six named buttons; the rest is under More. The film player puts play and skip in the middle on a phone.

## Not changed

Playback, downloads, recording, the guide's data, voice, deep links, D-pad behaviour and the backend.
