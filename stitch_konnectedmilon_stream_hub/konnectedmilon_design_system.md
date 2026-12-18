---
name: "KonnectedMilon Material 3 Dark"
description: "Material Design 3 dark-mode design system for KonnectedMilon remote camera monitoring, Tailscale host switching, telemetry, and bilingual live captions."
---

## Overview

KonnectedMilon is a mobile-first remote camera and home telemetry viewer designed for calm, high-contrast monitoring in low-light environments. Built on Google Material Design 3 (dark mode, baseline `#6750A4` source), it pairs deep neutral surfaces with tonal container elevation, crisp tabular metrics, and high-visibility teal active indicators (`#005046` / `#66FFE6`) for one-handed navigation and live stream legibility.

The visual tone is **technical, reliable, and immediate**: every control uses generous 48px+ touch targets, monospace network addresses (`<OLD_TAILSCALE_IP_4>:8765`), and scannable status pills without decorative clutter.

## Colors

The palette follows the Material Design 3 dark color scheme with tonal surface-container elevation and custom high-contrast teal navigation/caption accents for live video overlays.

- **Primary (`#D0BCFF`) & Primary Container (`#4F378B`):** Main call-to-action buttons ("Open Live View", "Connect", "Scan LAN / Pair PIN"), active switches, and primary interactive emphasis.
- **Surfaces (`#141218` to `#36343B`):** Deep neutral canvas (`#141218`, never pure `#000000`) stepping outward through `surface-container-low` (`#1D1B20`), `surface-container` (`#211F26`), `surface-container-high` (`#2B2930`), and `surface-container-highest` (`#36343B`).
- **Active Navigation & Speaker Badge (`#005046` / `#66FFE6`):** High-contrast deep teal pill (`nav-pill-active`) paired with bright mint-teal (`nav-icon-active`) for active bottom navigation tabs and speaker name badges.
- **Live Overlay Dock & Scrim (`#0D0E11`):** Frosted dark surface (`dock-surface`) for thumb-zone camera controls and 90% opacity lower-third bilingual caption scrims, paired with `#E3E2E6` English translation and `#B9CAC5` Bengali transcript text.
- **Semantic Status:** `success` (`#8DD8A1` / `#00522B`) for Online/Connected/Live states, `warning` (`#F5BF48` / `#5C4200`) for Standby/LAN Fallback, and `error` (`#F2B8B5` / `#8C1D18`) for Offline/Unreachable/Alert states.

```yaml
colors:
  primary: "#D0BCFF"
  on-primary: "#381E72"
  primary-container: "#4F378B"
  on-primary-container: "#EADDFF"
  secondary: "#CCC2DC"
  on-secondary: "#332D41"
  secondary-container: "#4A4458"
  on-secondary-container: "#E8DEF8"
  tertiary: "#EFB8C8"
  on-tertiary: "#492532"
  tertiary-container: "#633B48"
  on-tertiary-container: "#FFD8E4"
  error: "#F2B8B5"
  on-error: "#601410"
  error-container: "#8C1D18"
  on-error-container: "#F9DEDC"
  surface: "#141218"
  on-surface: "#E6E0E9"
  on-surface-variant: "#CAC4D0"
  surface-container-low: "#1D1B20"
  surface-container: "#211F26"
  surface-container-high: "#2B2930"
  surface-container-highest: "#36343B"
  outline: "#938F99"
  outline-variant: "#49454F"
  success: "#8DD8A1"
  on-success: "#00391C"
  success-container: "#00522B"
  on-success-container: "#A8F5BC"
  warning: "#F5BF48"
  on-warning: "#3D2B00"
  warning-container: "#5C4200"
  on-warning-container: "#FFE08B"
  nav-pill-active: "#005046"
  on-nav-pill-active: "#66FFE6"
  nav-icon-active: "#66FFE6"
  dock-surface: "#0D0E11"
  caption-primary: "#E3E2E6"
  caption-secondary: "#B9CAC5"
```

## Typography

**Roboto** serves as the primary UI and display typeface across the Material Design 3 type scale, paired with **Roboto Mono** for Tailscale IP addresses (`<OLD_TAILSCALE_IP_4>:8765`), LAN fallback routes, bitrates, and latency readouts, and **Noto Sans Bengali** for crisp multi-line Bengali live transcripts. All numeric metrics, timestamps, and network readouts use `tabular-nums`. Metric card labels are kept at 14px minimum (`label-lg` / `body-md`) to prevent clipping.

```yaml
typography:
  display-sm:
    fontFamily: "Roboto"
    fontSize: 36px
    fontWeight: 400
    lineHeight: 44px
    letterSpacing: 0px
  display-sm-mobile:
    fontFamily: "Roboto"
    fontSize: 32px
    fontWeight: 400
    lineHeight: 40px
    letterSpacing: 0px
  headline-lg:
    fontFamily: "Roboto"
    fontSize: 32px
    fontWeight: 400
    lineHeight: 40px
    letterSpacing: 0px
  headline-md:
    fontFamily: "Roboto"
    fontSize: 28px
    fontWeight: 400
    lineHeight: 36px
    letterSpacing: 0px
  headline-sm:
    fontFamily: "Roboto"
    fontSize: 24px
    fontWeight: 400
    lineHeight: 32px
    letterSpacing: 0px
  title-lg:
    fontFamily: "Roboto"
    fontSize: 22px
    fontWeight: 400
    lineHeight: 28px
    letterSpacing: 0px
  title-md:
    fontFamily: "Roboto"
    fontSize: 16px
    fontWeight: 500
    lineHeight: 24px
    letterSpacing: 0.15px
  title-sm:
    fontFamily: "Roboto"
    fontSize: 14px
    fontWeight: 500
    lineHeight: 20px
    letterSpacing: 0.1px
  body-lg:
    fontFamily: "Roboto"
    fontSize: 16px
    fontWeight: 400
    lineHeight: 24px
    letterSpacing: 0.5px
  body-md:
    fontFamily: "Roboto"
    fontSize: 14px
    fontWeight: 400
    lineHeight: 20px
    letterSpacing: 0.25px
  body-sm:
    fontFamily: "Roboto"
    fontSize: 12px
    fontWeight: 400
    lineHeight: 16px
    letterSpacing: 0.4px
  label-lg:
    fontFamily: "Roboto"
    fontSize: 14px
    fontWeight: 500
    lineHeight: 20px
    letterSpacing: 0.1px
  label-md:
    fontFamily: "Roboto"
    fontSize: 12px
    fontWeight: 500
    lineHeight: 16px
    letterSpacing: 0.5px
  label-sm:
    fontFamily: "Roboto"
    fontSize: 11px
    fontWeight: 500
    lineHeight: 16px
    letterSpacing: 0.5px
  mono-md:
    fontFamily: "Roboto Mono"
    fontSize: 14px
    fontWeight: 500
    lineHeight: 20px
    letterSpacing: 0px
  mono-sm:
    fontFamily: "Roboto Mono"
    fontSize: 12px
    fontWeight: 500
    lineHeight: 16px
    letterSpacing: 0px
  caption-en:
    fontFamily: "Roboto"
    fontSize: 16px
    fontWeight: 600
    lineHeight: 24px
    letterSpacing: 0.1px
  caption-bn:
    fontFamily: "Noto Sans Bengali"
    fontSize: 14px
    fontWeight: 400
    lineHeight: 22px
    letterSpacing: 0px
```

## Layout & Spacing

Mobile-first single-column **Fluid Grid** layout (`390px` target viewport) with `16px` horizontal page padding, `12px`–`16px` card gutters, and a strict `4px`/`8px` spacing rhythm. Interactive touch targets—including top app bar icon buttons (`48px × 48px`), bottom navigation tab targets (`48px` height), primary CTA buttons (`48px` height), and live camera dock buttons (`52px × 52px`)—are sized for comfortable one-handed thumb reach.

```yaml
spacing:
  gutter-xs: 4px
  gutter-sm: 8px
  gutter-md: 12px
  gutter-lg: 16px
  gutter-xl: 24px
  section: 24px
  page-margin: 16px
```

## Elevation & Depth

KonnectedMilon uses **tonal elevation** via Material 3 surface-container roles (`surface` → `surface-container-low` → `surface-container` → `surface-container-high`) rather than heavy drop shadows. Subtle `1px` `outline-variant` borders separate interactive cards only where needed. Over live video feeds, high-opacity dark scrims (`dock-surface` `#0D0E11` at 90% opacity) ensure caption and control legibility.

## Shapes

Material Design 3 shape scale: `4px` (`xs`) for filled text fields, `8px` (`sm`) for filter and status chips, `12px` (`md`) for cards and camera previews, `16px` (`lg`) for bottom docks, sheets, and FABs, `28px` (`xl`) for dialogs, and `9999px` (`full`) for pill buttons, circular icon actions, and navigation active indicators.

```yaml
rounded:
  xs: 4px
  sm: 8px
  DEFAULT: 12px
  md: 12px
  lg: 16px
  xl: 28px
  full: 9999px
```

## Motion & Micro-interaction

Motion is crisp and functional: button and chip state layers respond in `100ms`, while bottom sheets, live docks, and caption cards enter with a `250ms` decelerating curve (`cubic-bezier(0.2, 0, 0, 1)`). Respect `prefers-reduced-motion` and animate only `transform`, `opacity`, and color.

```yaml
motion:
  state-change:
    duration: 100ms
    delay: 0ms
    timingFunction: ease-out
  surface-enter:
    duration: 250ms
    delay: 0ms
    timingFunction: cubic-bezier(0.2, 0, 0, 1)
  surface-exit:
    duration: 150ms
    delay: 0ms
    timingFunction: cubic-bezier(0.3, 0, 1, 1)
```

## Voice & Content Strategy

- **Tone of voice:** Direct, technical, and reassuring. Report exact network states (`Tailscale IP <OLD_TAILSCALE_IP_4>:8765`, `24ms`, `2.4 Mbps`) without marketing fluff.
- **Capitalisation:** Title Case for screen titles, navigation tabs (`Host`, `Telemetry`, `Devices`, `Settings`, `Zones`), and primary button labels (`Open Live View`, `Scan LAN / Pair PIN`); Sentence case for descriptions and alert summaries.
- **Numbers & units:** Always use `tabular-nums` for bitrates (`2.4 Mbps`), latency (`24ms`), timestamps (`14:12`), and IP:port strings.

## Components

Component implementations live as individual HTML sticker sheet files in
`components/`. Each file contains the canonical, styled HTML components with
`<!-- COMPONENT: name -->` comment markers. Read each file before use.

- **Badge** → `@components/badge.html`: `badge-numeric`, `badge-dot`
- **Button** → `@components/button.html`: `button-primary`, `button-icon`, `button-with-icon`
- **Card** → `@components/card.html`: `card-elevated`, `card-action`, `card-interactive`, `card-interactive-2`
- **Chip** → `@components/chip.html`: `chip-action`, `chip-input`, `chip-with-icon`
