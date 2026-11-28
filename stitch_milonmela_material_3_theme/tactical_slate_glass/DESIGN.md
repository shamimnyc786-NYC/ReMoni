---
name: Tactical Slate Glass
colors:
  surface: '#0b1326'
  surface-dim: '#0b1326'
  surface-bright: '#31394d'
  surface-container-lowest: '#060e20'
  surface-container-low: '#131b2e'
  surface-container: '#171f33'
  surface-container-high: '#222a3d'
  surface-container-highest: '#2d3449'
  on-surface: '#dae2fd'
  on-surface-variant: '#bdc8d1'
  inverse-surface: '#dae2fd'
  inverse-on-surface: '#283044'
  outline: '#87929a'
  outline-variant: '#3e484f'
  surface-tint: '#7bd0ff'
  primary: '#8ed5ff'
  on-primary: '#00354a'
  primary-container: '#38bdf8'
  on-primary-container: '#004965'
  inverse-primary: '#00668a'
  secondary: '#4de082'
  on-secondary: '#003919'
  secondary-container: '#00b55d'
  on-secondary-container: '#003e1c'
  tertiary: '#ffc42f'
  on-tertiary: '#402d00'
  tertiary-container: '#e1a800'
  on-tertiary-container: '#584000'
  error: '#ffb4ab'
  on-error: '#690005'
  error-container: '#93000a'
  on-error-container: '#ffdad6'
  primary-fixed: '#c4e7ff'
  primary-fixed-dim: '#7bd0ff'
  on-primary-fixed: '#001e2c'
  on-primary-fixed-variant: '#004c69'
  secondary-fixed: '#6dfe9c'
  secondary-fixed-dim: '#4de082'
  on-secondary-fixed: '#00210c'
  on-secondary-fixed-variant: '#005227'
  tertiary-fixed: '#ffdf9f'
  tertiary-fixed-dim: '#f9bd22'
  on-tertiary-fixed: '#261a00'
  on-tertiary-fixed-variant: '#5c4300'
  background: '#0b1326'
  on-background: '#dae2fd'
  surface-variant: '#2d3449'
typography:
  display-lg:
    fontFamily: Plus Jakarta Sans
    fontSize: 40px
    fontWeight: '700'
    lineHeight: 48px
  display-lg-mobile:
    fontFamily: Plus Jakarta Sans
    fontSize: 32px
    fontWeight: '700'
    lineHeight: 40px
  headline-lg:
    fontFamily: Plus Jakarta Sans
    fontSize: 28px
    fontWeight: '600'
    lineHeight: 36px
  headline-md:
    fontFamily: Plus Jakarta Sans
    fontSize: 22px
    fontWeight: '600'
    lineHeight: 28px
  headline-sm:
    fontFamily: Plus Jakarta Sans
    fontSize: 18px
    fontWeight: '600'
    lineHeight: 24px
  body-lg:
    fontFamily: Inter
    fontSize: 16px
    fontWeight: '400'
    lineHeight: 24px
  body-md:
    fontFamily: Inter
    fontSize: 14px
    fontWeight: '400'
    lineHeight: 20px
  body-sm:
    fontFamily: Inter
    fontSize: 12px
    fontWeight: '400'
    lineHeight: 16px
  label-lg:
    fontFamily: Inter
    fontSize: 14px
    fontWeight: '600'
    lineHeight: 18px
  label-md:
    fontFamily: Inter
    fontSize: 12px
    fontWeight: '500'
    lineHeight: 16px
  label-sm:
    fontFamily: Inter
    fontSize: 10px
    fontWeight: '600'
    lineHeight: 14px
    letterSpacing: 0.06em
  metric-readout:
    fontFamily: Inter
    fontSize: 13px
    fontWeight: '700'
    lineHeight: 16px
    letterSpacing: 0.02em
  transcript-primary:
    fontFamily: Inter
    fontSize: 15px
    fontWeight: '500'
    lineHeight: 22px
  transcript-secondary:
    fontFamily: Inter
    fontSize: 13px
    fontWeight: '400'
    lineHeight: 20px
rounded:
  sm: 0.25rem
  DEFAULT: 0.5rem
  md: 0.75rem
  lg: 1rem
  xl: 1.5rem
  full: 9999px
spacing:
  gutter: 1rem
  gutter-compact: 0.5rem
  margin: 1rem
  margin-tablet: 1.5rem
  space-xxs: 0.125rem
  space-xs: 0.25rem
  space-sm: 0.5rem
  space-md: 1rem
  space-lg: 1.5rem
  space-xl: 2rem
  space-2xl: 3rem
---

## Brand & Style

This design system expresses a high-precision, mission-critical operations aesthetic tailored for
modern Android enterprise environments. Merging tactical telemetry utility with refined dark
glassmorphism, the interface prioritizes situational awareness, low-latency visual parsing, and
operational calm under dynamic conditions.

### Target Audience & Emotional Intent

- **Audience:** Tactical operators, audio-visual monitoring technicians, and multi-lingual field
  coordinators managing live feeds, stream telemetry, and localized bilingual intelligence.
- **Tone:** Methodical, hyper-precise, resilient, and unobtrusive. The interface recedes into the
  physical environment while highlighting live data states, signal anomalies, and critical
  audio/video thresholds.

### Aesthetic Paradigm

- **Dark Glassmorphic Utility:** Layered translucent surfaces with sub-pixel refraction borders
  (`rgba(255, 255, 255, 0.08)` to `rgba(56, 189, 248, 0.2)`), resting over deep slate substrates to
  eliminate ocular fatigue during sustained night operations.
- **Physical Structure:** Structural nesting uses fluid rounded cards (`rounded-2xl` / 16px)
  containing pill-shaped interactive chips, meters, and status badges (`rounded-full` / 9999px).
- **Tactical Scannability:** Real-time data points (FPS, dBFS, bitrate, latency) feature fixed-pitch
  tabular tracking paired with semantic glow states to signify health, saturation, or clipping.

## Colors

The palette is engineered specifically for OLED/AMOLED efficiency, deep shadow contrast, and rapid
cognitive identification of status changes.

### Surface Architecture

- **Surface Void / Base Canvas:** `#0b0f19` (Absorptive deep black-slate base)
- **Surface Container (Lowest):** `#0f172a` (Default container tone)
- **Surface Glass (Default):** `rgba(15, 23, 42, 0.72)` with 16px background blur
- **Surface Glass (Elevated):** `rgba(30, 41, 59, 0.60)` with 24px background blur
- **Surface Glass (Highlight):** `rgba(56, 189, 248, 0.08)` for active tactical focus

### Key Accents & Semantic Signals

- **Primary (Electric Cyan `#38bdf8`):** System focus, key interactive affordances, operational lock
  markers, and primary signal routing.
- **Live / Nominal (Mint Green `#4ade80`):** Nominal telemetry states, live audio/video stream
  indicators, healthy dBFS levels (-24 to -6 dBFS), and active carrier connections.
- **Caution / Throttled (Warning Amber `#fbbf24`):** Frame drops, buffer bloat warnings, signal
  degrade, and nearing ceiling dBFS (-6 to -1 dBFS).
- **Alert / Overload (Alert Rose `#fb7185`):** Signal loss, clipping (0 dBFS+), cryptographic
  mismatch, and mission-critical disconnects.
- **Neutral / Text:** `#f8fafc` for primary high-contrast readouts, `#94a3b8` for secondary
  telemetry labels, and `#475569` for deactivated tracks and mute markers.

## Typography

The typographical framework balances structural authority with numerical and linguistic precision.

### Type Pairings & Behavioral Logic

- **Plus Jakarta Sans (Headings & Primary Modals):** Selected for structural geometry and low visual
  distortion on Android densities. Ensures command dashboards stay clean and readable at a glance.
- **Inter (Body, Bilingual Transcripts, & System Metrics):** Utilized for optical neutrality. For
  numerical readouts (FPS, latency, dBFS), CSS font feature settings
  `font-feature-settings: "tnum" on, "cv05" on, "zero" on` are mandatory to prevent layout flutter
  during real-time data updates.

### Bilingual Transcript Hierarchy (Bengali & English)

- **Primary Transcript (Active Target Language):** Styled via `transcript-primary` in `#f8fafc`.
  Bengali scripts require a line-height multiplier of 1.45x (minimum 22px on 15px font) to prevent
  matra clipping.
- **Secondary Transcript (Translation / Ground Reference):** Rendered in `transcript-secondary` with
  `#94a3b8` directly stacked below the primary utterance with an 8px vertical gap.

## Layout & Spacing

A strictly metric 4px/8px grid system ensures predictable alignment across diverse Android form
factors (handhelds, rugged tablets, and foldable cockpits).

### Responsive Layout Strategy

- **Compact Handheld (< 600dp):** Single-column stacked viewport. Margins locked to `margin` (16px),
  gutters set to `gutter-compact` (8px). Telemetry panels collapse into horizontal scrolling pill
  carousels above the primary preview.
- **Medium / Foldable (600dp - 840dp):** 8-column layout. 16px margins and gutters. Side-by-side
  arrangement: 5 columns for live AV preview and dBFS monitoring; 3 columns for persistent bilingual
  transcripts.
- **Expanded / Tablet (> 840dp):** 12-column layout. 24px margins (`margin-tablet`) and 16px gutters
  (`gutter`). Tri-pane configuration: live AV canvas (6 cols), bilingual intelligence log (4 cols),
  diagnostic/FPS telemetry stack (2 cols).

### Density & Compactness Rules

- Spacing inside tactical meters and indicator groups relies on `space-xxs` (2px) and `space-xs`
  (4px) to preserve data density without violating finger-touch targets (minimum 48x48dp bounding
  box for user controls).

## Elevation & Depth

Visual hierarchy uses tactical optical physics: light attenuation, structural borders, and localized
frosted glass instead of heavy opaque drop shadows.

### The Glass Surface Hierarchy

- **Level 0 (Canvas Void):** Solid `#0b0f19`. No elevation, pure canvas.
- **Level 1 (Docked Containers & Stream Cards):** Background `rgba(15, 23, 42, 0.75)`, backdrop blur
  16px. Border stroke: 1px solid `rgba(255, 255, 255, 0.08)`. Inner top highlight: 1px stroke
  `rgba(255, 255, 255, 0.04)`.
- **Level 2 (Tactical Glass Pills & Floating Controls):** Background `rgba(30, 41, 59, 0.65)`,
  backdrop blur 20px. Border stroke: 1px solid `rgba(56, 189, 248, 0.25)`. Ambient glow:
  `0px 4px 16px rgba(0, 0, 0, 0.45)`.
- **Level 3 (Alerts, Overlays & Popovers):** Background `rgba(15, 23, 42, 0.90)`, backdrop blur
  32px. Border stroke: 1px solid `rgba(251, 113, 133, 0.4)` (on critical state) or
  `rgba(56, 189, 248, 0.5)` (standard action). Drop shadow: `0px 12px 32px rgba(0, 0, 0, 0.70)`.

### Border Stroke Logic

Tactical borders serve as structural edges. Never deploy a glass container without a boundary
stroke. All strokes use translucent white or primary/semantic accents at 10%–30% opacity to mimic
edge-lit acrylic sheets.

## Shapes

The design system maintains strict differentiation between data containers and interactive tactical
triggers:

### Geometry System

- **Macro Containers (`rounded-2xl` / 16px):** Used exclusively for structural components—video feed
  containers, bilingual transcript log cards, and diagnostic telemetry groups.
- **Interactive Pills (`rounded-full` / 9999px):** Used for micro components—quick-action toggles,
  status pills, live FPS/dBFS badges, and chip filters.
- **Micro Radii (`rounded-sm` / 4px):** Confined exclusively to continuous signal meters (e.g.,
  individual segmented tick blocks of the dBFS bar).

## Components

### 1. Tactical Buttons & Glass Pills

- **Primary Action Button:** Fully rounded pill (`rounded-full`), height 44dp. Background of solid
  `#38bdf8` with `#0b0f19` bold typography (`label-lg`). Under extreme alert mode, transforms to
  `#fb7185`.
- **Glass Action Pill:** Fully rounded (`rounded-full`), height 36dp. Background
  `rgba(30, 41, 59, 0.60)`, 1px stroke of `rgba(255, 255, 255, 0.12)`, text `#f8fafc`. On
  active/pressed state, stroke transitions to `#38bdf8` with a 4px electric cyan ambient glow
  (`rgba(56, 189, 248, 0.2)`).

### 2. Telemetry Chips (FPS & dBFS Meters)

- **FPS Chip:** `rounded-full` glass pill with tabular digits. Consists of a 6px status LED
  (`#4ade80` for 55–60 FPS, `#fbbf24` for 30–54 FPS, `#fb7185` under 30 FPS) followed by monospaced
  `metric-readout` text (`e.g., 59.94 FPS`).
- **dBFS Peak-Meter Module:** Encased in a `rounded-2xl` card. Displays a segmented horizontal or
  vertical array of 24 tick blocks. Ticks -∞ to -6 dBFS glow in Mint Green (`#4ade80`); -6 to -1
  dBFS shift to Amber (`#fbbf24`); 0 dBFS and clipping trigger continuous Rose (`#fb7185`) latching.
  Numeric readout sits in `metric-readout` tabular text.

### 3. Bilingual Transcript Cards

- **Container:** `rounded-2xl` glass card with top-to-bottom internal auto-layout (`space-sm`).
- **Header:** Timestamp pill in `space-xs` padding, displaying synchronous timecode (`00:14:22.08`)
  alongside speaker identification tag.
- **Content Block:** Primary spoken language (Bengali or English) displayed in `transcript-primary`
  (`#f8fafc`). The translated pairing follows immediately below in `transcript-secondary`
  (`#94a3b8`), separated by a hairline divider `rgba(255, 255, 255, 0.06)`.

### 4. Inputs & Search Fields

- Fully pill-shaped (`rounded-full`) or smooth rounded container (`rounded-xl`). Background
  `rgba(11, 15, 25, 0.8)`. Outer border 1px `rgba(255, 255, 255, 0.1)`. Focus state illuminates
  border to `#38bdf8` with zero layout shift.

### 5. Selection Controls (Checkboxes & Radios)

- **Checkboxes:** `rounded-md` (6px) with deep slate fill and 1px border. Checked state fills with
  `#38bdf8` and an ink-black tick.
- **Radio Buttons:** Concentric `rounded-full` pills. Outer ring lights with `#38bdf8`, inner dot is
  a 6px `#38bdf8` emitter with a soft blur halo.