---
name: Precision Telemetry M3
colors:
  surface: '#121316'
  surface-dim: '#121316'
  surface-bright: '#38393c'
  surface-container-lowest: '#0d0e11'
  surface-container-low: '#1b1b1f'
  surface-container: '#1f1f23'
  surface-container-high: '#292a2d'
  surface-container-highest: '#343538'
  on-surface: '#e3e2e6'
  on-surface-variant: '#b9cac5'
  inverse-surface: '#e3e2e6'
  inverse-on-surface: '#2f3034'
  outline: '#84948f'
  outline-variant: '#3b4a46'
  surface-tint: '#00dfc4'
  primary: '#70ffe5'
  on-primary: '#00372f'
  primary-container: '#00e5c9'
  on-primary-container: '#006155'
  inverse-primary: '#006b5d'
  secondary: '#ffb954'
  on-secondary: '#452b00'
  secondary-container: '#c3841b'
  on-secondary-container: '#3c2500'
  tertiary: '#ffe1df'
  on-tertiary: '#68000c'
  tertiary-container: '#ffbbb6'
  on-tertiary-container: '#ac1020'
  error: '#ffb4ab'
  on-error: '#690005'
  error-container: '#93000a'
  on-error-container: '#ffdad6'
  primary-fixed: '#41fcdf'
  primary-fixed-dim: '#00dfc4'
  on-primary-fixed: '#00201b'
  on-primary-fixed-variant: '#005046'
  secondary-fixed: '#ffddb4'
  secondary-fixed-dim: '#ffb954'
  on-secondary-fixed: '#291800'
  on-secondary-fixed-variant: '#633f00'
  tertiary-fixed: '#ffdad7'
  tertiary-fixed-dim: '#ffb3ae'
  on-tertiary-fixed: '#410004'
  on-tertiary-fixed-variant: '#930015'
  background: '#121316'
  on-background: '#e3e2e6'
  surface-variant: '#343538'
typography:
  display-lg:
    fontFamily: Plus Jakarta Sans
    fontSize: 57px
    fontWeight: '700'
    lineHeight: 64px
    letterSpacing: -0.25px
  headline-lg:
    fontFamily: Plus Jakarta Sans
    fontSize: 32px
    fontWeight: '600'
    lineHeight: 40px
    letterSpacing: 0px
  headline-lg-mobile:
    fontFamily: Plus Jakarta Sans
    fontSize: 26px
    fontWeight: '600'
    lineHeight: 32px
    letterSpacing: 0px
  headline-md:
    fontFamily: Plus Jakarta Sans
    fontSize: 24px
    fontWeight: '600'
    lineHeight: 32px
    letterSpacing: 0px
  title-lg:
    fontFamily: Plus Jakarta Sans
    fontSize: 20px
    fontWeight: '600'
    lineHeight: 26px
    letterSpacing: 0px
  title-md:
    fontFamily: Plus Jakarta Sans
    fontSize: 16px
    fontWeight: '600'
    lineHeight: 24px
    letterSpacing: 0.15px
  body-lg:
    fontFamily: Plus Jakarta Sans
    fontSize: 16px
    fontWeight: '400'
    lineHeight: 24px
    letterSpacing: 0.5px
  body-md:
    fontFamily: Plus Jakarta Sans
    fontSize: 14px
    fontWeight: '400'
    lineHeight: 20px
    letterSpacing: 0.25px
  body-sm:
    fontFamily: Plus Jakarta Sans
    fontSize: 12px
    fontWeight: '400'
    lineHeight: 16px
    letterSpacing: 0.4px
  label-lg:
    fontFamily: Plus Jakarta Sans
    fontSize: 14px
    fontWeight: '600'
    lineHeight: 20px
    letterSpacing: 0.1px
  label-md:
    fontFamily: Plus Jakarta Sans
    fontSize: 12px
    fontWeight: '600'
    lineHeight: 16px
    letterSpacing: 0.5px
  label-sm:
    fontFamily: Plus Jakarta Sans
    fontSize: 11px
    fontWeight: '600'
    lineHeight: 14px
    letterSpacing: 0.5px
rounded:
  sm: 0.25rem
  DEFAULT: 0.5rem
  md: 0.75rem
  lg: 1rem
  xl: 1.5rem
  full: 9999px
spacing:
  gutter: 1rem
  gutter-tablet: 1.5rem
  gutter-desktop: 1.5rem
  margin: 1rem
  margin-tablet: 1.5rem
  margin-desktop: 2rem
  space-xs: 0.25rem
  space-sm: 0.5rem
  space-md: 1rem
  space-lg: 1.5rem
  space-xl: 2rem
---

## Brand & Style

The design system establishes a high-performance, dark-mode-first environment tailored for companion
apps managing live hardware, host connections, and real-time telemetry. The visual language blends
Google Material 3 (Material You) architectural primitives with an industrial, precision-engineered
IoT aesthetic.

### Core Attributes

- **Real-Time Responsiveness:** Visual states instantly reflect active device connectivity,
  low-latency telemetry updates, and diagnostic alerts without interface lag.
- **Instrument-Grade Focus:** High-contrast data presentation eliminates ambiguity during host
  runtime, sensor calibrations, and system monitoring.
- **Tonal Architecture:** Built on layered charcoal surfaces with calibrated surface-container
  tiers, replacing heavy drop shadows with structured luminance shifts.

### Design Movement

Modern Industrial Material 3: Tactile digital instruments utilizing pill-shaped controls, tonal
depth, high-visibility status indicators, and deliberate electric cyan accents that guide attention
to critical telemetry feeds.

## Colors

The palette adheres strictly to dark-mode-first ergonomics, engineered for prolonged viewing and
high legibility in low-light environments.

### Roles & Tokens

- **Primary (`#00E5C9`):** Electric cyan used for active telemetry, verified connections, positive
  toggles, and primary action affordances. Tinted highlights utilize `#80F5E4`, while
  pressed/focused states fall back to `#00BFA5`.
- **Secondary (`#FFB74D`):** Vivid amber allocated for reconnecting loops, degraded sensor
  bandwidth, and cautionary warnings. Deep warning surfaces leverage `#FFA000`.
- **Tertiary / Error (`#FF5252`):** Soft coral red used strictly for hardware disconnects,
  unrecoverable runtime faults, packet loss drops, and destructive confirmations. Deep container
  states leverage `#BA1A1A`.
- **Surface Hierarchy:**
    - `surface-dim`: `#0F1012` (Background underlays and canvas floors)
    - `surface`: `#121316` (Default canvas and baseline layer)
    - `surface-container-low`: `#1A1C1E` (Grouped container regions and list backplates)
    - `surface-container`: `#1E2024` (Standard interactive cards and input fields)
    - `surface-container-high`: `#26292E` (Elevated modal sheets, popups, and active headers)
    - `surface-container-highest`: `#2E3238` (Divider fills, hover overlays, and inactive chip
      bounds)
- **On-Surface Content:**
    - High-emphasis text & icons: `#EDF1F5` (95% luminance)
    - Medium-emphasis metadata: `#A6ABB4` (70% luminance)
    - Disabled / outline states: `#61666F` (38% luminance)

## Typography

Typography balances geometric clarity with high-density data readability. Plus Jakarta Sans serves
across all roles, providing open counters and distinct tabular numerals essential for live telemetry
readouts.

### Scaling & Application

- **Telemetry Readouts:** Numerical sensor values, packet latency, and IP designations use
  `title-lg` or `headline-md` set to tabular alignment where possible.
- **Responsive Handling:** `headline-lg` steps down to `headline-lg-mobile` below 600dp viewport
  widths to prevent truncation in compact app bars and top monitoring sheets.
- **Labels & Micro-Copy:** `label-sm` is reserved for uppercase state tags, connection protocol
  badges, and hardware pin labels, with letter-spacing set to `0.5px` to maintain legibility against
  dark tonal backdrops.

## Layout & Spacing

The layout model enforces a strict 8dp grid (represented in rem units), transitioning to a 4dp
baseline for compact telemetry metrics and badge alignment.

### Grid & Form Factors

- **Mobile Handset (< 600dp):** Single-column layout with 4-column sub-grid, `margin: 1rem` (16dp),
  and `gutter: 1rem`. Cards and data widgets stretch edge-to-edge within safe margins. Bottom
  navigation bar anchors high-frequency destinations.
- **Tablet / In-Vehicle Displays (600dp - 840dp):** 8-column layout with split diagnostic views,
  `margin: 1.5rem`, and `gutter: 1.5rem`. Replaces bottom bar with a persistent M3 navigation rail.
- **Desktop / Large Dashboard (> 840dp):** 12-column layout with fixed navigation drawer,
  `margin: 2rem`, and `gutter: 1.5rem`. Enables multi-pane monitoring (Host status on left,
  telemetry stream on right).

### Component Layout Rules

- Sensor data tiles stack vertically on mobile and reflow into a multi-column balanced matrix on
  tablet/desktop layouts.
- Dynamic telemetry stream containers lock their scroll container independently from app bars and
  navigation components.

## Elevation & Depth

Visual hierarchy is constructed through M3 tonal elevation tiers rather than harsh cast shadows,
preventing visual noise in deep charcoal themes.

### Depth Implementation

- **Level 0 (Flat):** `surface` (`#121316`). Applied to outer background canvas. Zero elevation
  offset.
- **Level 1 (Resting Cards & Tiles):** `surface-container` (`#1E2024`). No shadow; distinguished
  purely by contrast against the `surface` floor.
- **Level 2 (Active/Pressed Cards, Pickers):** `surface-container-high` (`#26292E`) paired with an
  ambient tinted glow: `0px 2px 8px rgba(0, 0, 0, 0.40)`.
- **Level 3 (Bottom Sheets & App Bars):** `surface-container-high` (`#26292E`) with a 1px boundary
  stroke of `surface-container-highest` (`#2E3238`) at 50% opacity.
- **Level 4 (Dialogs & Critical Overlays):** `surface-container-highest` (`#2E3238`) with ambient
  shadow `0px 8px 24px rgba(0, 0, 0, 0.65)`.
- **Active State Highlights:** Connected states and active toggles project a subtle 12% opacity
  primary halo (`rgba(0, 229, 201, 0.12)`) around border boundaries.

## Shapes

The design system standardizes on Material 3 expressive contours, using 16dp (`rounded-lg`) to 24dp
(`rounded-xl`) radii to soften dense industrial data presentations.

### Shape Scale Assignments

- **Micro Elements (8dp / base roundedness):** Checkboxes, nested status badges, and internal
  telemetry graph nodes.
- **Standard Containers (16dp / `rounded-lg`):** Diagnostic metric cards, input fields, dropdown
  menus, and list items.
- **Hero Containers (24dp / `rounded-xl`):** Host status hero cards, modal bottom sheets, floating
  diagnostic windows, and connection setup prompts.
- **Full Pill (`9999px`):** Action buttons, filter chips, top app bar search fields, and runtime
  status pills.

## Components

### Buttons

- **Filled Primary:** Background `#00E5C9`, label/icon `#121316` (bold weight). 48dp height minimum,
  fully rounded pill shape. Used for high-intent commands (Connect, Flash Firmware, Save
  Configuration).
- **Tonal Button:** Background `#26292E`, label `#00E5C9`. Pill shape. Used for secondary actions
  (Ping Host, Calibrate).
- **Outlined Button:** Border 1px `#2E3238`, label `#EDF1F5`. Used for benign actions (Logs,
  Documentation).
- **Destructive Button:** Background `rgba(255, 82, 82, 0.12)`, border 1px `#FF5252`, label
  `#FF5252`. Used for Disconnect and Host Reset.

### Status Pills & Chips

- **Status Indicator Pill:** 24dp to 32dp height, fully rounded.
    - *Connected / Online:* Background `rgba(0, 229, 201, 0.12)`, border 1px
      `rgba(0, 229, 201, 0.40)`, text `#00E5C9`, with a 6dp pulsing solid cyan dot.
    - *Reconnecting / Warning:* Background `rgba(255, 183, 77, 0.12)`, border 1px
      `rgba(255, 183, 77, 0.40)`, text `#FFB74D`.
    - *Disconnected / Error:* Background `rgba(255, 82, 82, 0.12)`, border 1px
      `rgba(255, 82, 82, 0.40)`, text `#FF5252`.
- **Filter & Selection Chips:** Height 32dp, shape 8dp or pill. Inactive: `#1E2024` with `#A6ABB4`
  label. Active: `#00E5C9` tint at 15% opacity with `#00E5C9` label and 1px border.

### Telemetry & Action Cards

- **Tonal Sensor Card:** Built on `surface-container` (`#1E2024`) with 16dp corner radius. Internal
  padding 16dp. Header displays sensor type and pinpoint status dot; center displays tabular metric
  readout (`title-lg`); footer displays sparkline or trend delta.
- **Host Link Hero Card:** Built on `surface-container-high` (`#26292E`) with 24dp corner radius.
  Features active connection indicator, host IP string, real-time packet loss bar, and direct toggle
  switch.

### Lists

- Two-line and three-line list items set against transparent or `surface-container-low` rows.
- Minimum touch target 56dp. Separators utilize 1px `surface-container-highest` (`#2E3238`) with
  16dp leading and trailing indents.

### Input Fields

- Filled variant with resting background `#1E2024`, 16dp top-corner radius (or full 16dp rounded
  box), bottom active indicator line in `#00E5C9`.
- Placeholder text in `#61666F`; entered text in `#EDF1F5`. Dedicated monospaced styling for IP
  address, port, and token inputs.

### Checkboxes, Radios & Switches

- **Switch:** 32dp track height with pill shape. Inactive track: `#26292E`, inactive thumb:
  `#61666F`. Active track: `#00E5C9`, active thumb: `#121316`.
- **Checkbox & Radio:** Selected border and interior `#00E5C9` with `#121316` checkmark. Unselected
  border `#61666F` with transparent fill.

### Navigation Bars & Top App Bars

- **M3 Top App Bar:** Surface `#121316` resting, elevates to `#1E2024` on scroll. Title aligned to
  left (`title-lg`) with trailing status indicator and icon buttons.
- **M3 Navigation Bar:** Fixed bottom bar for mobile, height 80dp, surface `#1A1C1E`. Active
  indicator uses a pill-shaped container tinted `#00E5C9` with 15% opacity, housing an active
  `#00E5C9` icon.