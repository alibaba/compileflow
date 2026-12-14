# Workbench Design System

Use the shared styles and components below to keep Workbench pages consistent. The guide covers layout, interaction, and accessibility; the actual design-token values are defined in code.

## Theme and component implementation

| Concern                                                                  | Source                                               |
| ------------------------------------------------------------------------ | ---------------------------------------------------- |
| Color, spacing, type, radius, shadow, motion, layout, and z-index tokens | `web/src/shared/styles/variables.css`                |
| Designer node colors (TypeScript)                                        | `web/src/shared/styles/design-tokens.ts`             |
| Global styles and theme overrides                                        | `web/src/global.css`                                 |
| Shared panel styles                                                      | `web/src/shared/styles/surfaces.css`                 |
| Ant Design light/dark integration                                        | `web/src/shared/contexts/ThemeContext.tsx`           |
| Reusable page structures                                                 | `web/src/shared/components/page/`                    |
| Designer layout and common controls                                      | `web/src/authoring/designer/components/Designer.css` |
| Component-specific styling                                               | Colocated `*.module.css` or designer component CSS   |

Do not copy token values into documentation or component-local variables. Add a semantic token to
[`variables.css`](../../web/src/shared/styles/variables.css) when a value has meaning across multiple components.

`StudioStage` is a deliberately dark branded surface in both application themes. Its title, text, inset, focus, and accent colors use the shared `--studio-stage-*` tokens; do not substitute ordinary light-theme text tokens inside that surface.

## Visual Principles

- Keep navigation visually consistent across Home, Learn, Build, and Operate.
- Give Home a distinctive product introduction through real workflow definitions and purposeful, bounded motion. Distinguish illustrative topology from runtime state; never present fabricated operational evidence.
- Use full-width page sections and stable layout regions instead of nested decorative cards.
- Reserve cards for repeated records, metrics, or dedicated work areas.
- Keep panel headings concise; use display type only for page-level introductions.
- Use semantic status colors in addition to text or icons, never as the only signal.
- Keep borders, shadows, gradients, and animation restrained in operational views.
- Preserve stable dimensions for toolbars, graph controls, counters, and table actions.
- Let content wrap before shrinking text; never allow labels or controls to overlap.

## Components

Use Ant Design or an existing shared component before creating a new control:

| Need                   | Preferred control                                |
| ---------------------- | ------------------------------------------------ |
| Tool action            | Icon button with an accessible label and tooltip |
| Binary setting         | Switch or checkbox                               |
| Small mode set         | Segmented control                                |
| View selection         | Tabs                                             |
| Bounded number         | InputNumber, slider, or stepper                  |
| Option set             | Select or menu                                   |
| Status/type/level      | `SemanticTag`                                    |
| Page title and context | `PageHeader`                                     |
| Filters                | `FilterBar`                                      |
| Repeated metrics       | `MetricGrid`                                     |
| Framed work area       | `SurfacePanel`                                   |

Use the icon libraries already installed. Do not add hand-drawn SVG controls when a standard icon conveys the action,
and do not render untrusted SVG or HTML through `dangerouslySetInnerHTML`.

## Tokens And Themes

Components consume semantic variables such as backgrounds, text, borders, focus rings, and module accents. They must not
assume that a light-theme color remains readable in dark mode.

`ThemeContext` selects Ant Design's algorithm and applies the `data-theme` attribute used by CSS tokens.
`variables.css` defines shared CSS tokens; `global.css` also supplies global styles and theme overrides. Designer node
colors consumed by graph rendering are defined in `design-tokens.ts`. Check the computed
styles in both themes when changing a token. Test theme switching through `ThemeContext`, rather than changing
document styles from individual components.

## Layout And Responsive Behavior

- Use the shared page width and application shell dimensions.
- Prefer CSS grid/flex constraints and `minmax()` over viewport-dependent font scaling.
- Keep desktop table workflows usable at narrow widths with explicit column priorities or horizontal scrolling.
- Keep the designer canvas as the primary unframed work surface; palettes and properties remain stable tools around it.
- Validate at mobile and desktop viewports when a change affects navigation, panels, modals, or fixed controls.

## Accessibility

- Every interactive element must be keyboard reachable.
- Icon-only controls require an accessible name and visible tooltip.
- Preserve visible focus states using the shared focus token.
- Associate form labels, descriptions, and validation errors with their controls.
- Honor `prefers-reduced-motion` for nonessential motion.
- Verify contrast in both themes; do not infer accessibility from token names alone.

## Verification

Before submitting a UI change, check it in both themes, at narrow and wide widths, and using only the keyboard. Then run type-check, lint, the relevant unit tests, and the affected Playwright smoke path.
