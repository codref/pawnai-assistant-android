# Design system

Everything visual comes from `app/src/main/kotlin/com/pawnai/assistant/ui/hud/`. The palette and shapes match
the Linux HUD (`pawnai-assistant/ui/src/styles/tokens.css`). `DesignRulesTest` fails the build when a screen
brings its own shapes, sizes, colours, glyph icons or Material widgets.

| Need | Use |
|---|---|
| Colour | `Pawn.*`: Cyan acts, Amber warns, Fault breaks, Think thinks, Speak talks, Rec records, Muted explains |
| Text | `HudText` in one of eight `HudType` styles; `NeonTitle`, `SectionHeader`, `HudLabel` |
| Icon | `HudIcons` with `HudIcon` (24×24, 1.7 line, square caps) or `HudIconButton` |
| Action | `HudButton` (one `filled` per page), `HudChip`, `HudAction` in sheets |
| Choice | `HudChoice`, `HudToggle`, `HudSwitchRow`, `HudRadio`, `HudCheck`, `HudSlider` |
| Text input | `HudField`, `HudLine` (one line, done key), `HudPrompt` (the terminal line) |
| Surface | `HudCard` (calls for attention), `hudPanel()`, `HudRow`, `HudSheet`, `HudDialog`, `HudMenu`, `HudScreen` |
| Nothing to show | `HudState`, `HudLoading`: say what happened and what to do next |
| Cover | `ui/player/Cover`; without artwork, `hud/CoverArt` draws the same scene as the portal |
| Effect | `neonGlow`, `neonSweep` (something switched), `glitch`, `scanlines`, `coverBackdrop`, `Spectrum` |

Rules:

- Touch targets are 48 dp; the drawing inside may be smaller. Every icon that acts has a label for the screen reader.
- Continuous motion asks `LocalMotion` first: it is false for pages kept warm off-screen and when the phone's
  animations are off.
- Effects are plain path draws (no blur), so they run on every supported phone.

Fonts (all OFL): Orbitron for titles and numbers (`licenses/Orbitron-OFL.txt`), Share Tech Mono for labels,
JetBrains Mono for everything read.
