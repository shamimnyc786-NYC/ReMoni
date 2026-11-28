# Konnected — Material 3 Design System Specification (DESIGN.md)

This document specifies the unified Material 3 design tokens and theme architecture for
**Konnected** (encompassing both companion apps: **KonnectedMilon** viewer and **KonnectedHost**
background host node). Designed to map directly into native Android Jetpack Compose
(`androidx.compose.material3`).

---

## 1. Color Palette & Semantic Roles

The visual language follows **Precision Telemetry M3**: a deep charcoal foundation with
high-contrast electric cyan/teal accents for active streaming and healthy connections, amber for
warnings, and coral red for offline/error states.

### Dark Color Scheme (Primary Focus)

| Token Role                  | Hex Code  | Jetpack Compose Token         | Usage Description                                                             |
|:----------------------------|:----------|:------------------------------|:------------------------------------------------------------------------------|
| **primary**                 | `#00E5C9` | `PrimaryDark`                 | Electric cyan/teal; active status badges, primary action buttons, key metrics |
| **onPrimary**               | `#003830` | `OnPrimaryDark`               | High-contrast text/icons on primary fill                                      |
| **primaryContainer**        | `#005046` | `PrimaryContainerDark`        | Active filter chips, highlighted telemetry panels                             |
| **onPrimaryContainer**      | `#66FFE6` | `OnPrimaryContainerDark`      | Accented text/icons on primary container                                      |
| **secondary**               | `#7EDAD0` | `SecondaryDark`               | Secondary controls, inactive toggles, icon tints                              |
| **onSecondary**             | `#003732` | `OnSecondaryDark`             | Content on secondary surfaces                                                 |
| **secondaryContainer**      | `#344B48` | `SecondaryContainerDark`      | Subtle pill fills, metric background chips                                    |
| **onSecondaryContainer**    | `#BBECE5` | `OnSecondaryContainerDark`    | Content on secondaryContainer                                                 |
| **tertiary**                | `#FFB951` | `TertiaryDark`                | Amber telemetry warnings, reconnecting status, thermal warnings               |
| **onTertiary**              | `#452B00` | `OnTertiaryDark`              | Text/icons on tertiary fill                                                   |
| **tertiaryContainer**       | `#634000` | `TertiaryContainerDark`       | Warning banners and elevated warning cards                                    |
| **onTertiaryContainer**     | `#FFDDB5` | `OnTertiaryContainerDark`     | Text on tertiaryContainer                                                     |
| **error**                   | `#FFB4AB` | `ErrorDark`                   | Hardware errors, disconnected state, crash loop alerts                        |
| **onError**                 | `#690005` | `OnErrorDark`                 | Text on error fill                                                            |
| **errorContainer**          | `#93000A` | `ErrorContainerDark`          | Error card container backgrounds                                              |
| **onErrorContainer**        | `#FFDAD6` | `OnErrorContainerDark`        | Text on errorContainer                                                        |
| **background**              | `#121316` | `BackgroundDark`              | Global canvas backdrop                                                        |
| **onBackground**            | `#E2E2E6` | `OnBackgroundDark`            | Standard body and label typography                                            |
| **surface**                 | `#121316` | `SurfaceDark`                 | TopAppBar, NavigationBar background                                           |
| **onSurface**               | `#E2E2E6` | `OnSurfaceDark`               | High-emphasis text and icons on surface                                       |
| **surfaceVariant**          | `#3F4947` | `SurfaceVariantDark`          | Outlined card borders, card dividers                                          |
| **onSurfaceVariant**        | `#BFC9C6` | `OnSurfaceVariantDark`        | Secondary metadata labels, stream info text                                   |
| **outline**                 | `#899391` | `OutlineDark`                 | Card borders, inactive controls stroke                                        |
| **outlineVariant**          | `#3F4947` | `OutlineVariantDark`          | Dividers and subtle container separators                                      |
| **surfaceContainerLowest**  | `#0D0E11` | `SurfaceContainerLowestDark`  | Inset camera viewports, terminal/log views                                    |
| **surfaceContainerLow**     | `#1B1B1F` | `SurfaceContainerLowDark`     | Level 1 card elevation                                                        |
| **surfaceContainer**        | `#202024` | `SurfaceContainerDark`        | Default card and panel surfaces                                               |
| **surfaceContainerHigh**    | `#2A2A2F` | `SurfaceContainerHighDark`    | Highlighted metric cards, modals, sheets                                      |
| **surfaceContainerHighest** | `#35353A` | `SurfaceContainerHighestDark` | Dialog surfaces, elevated chips                                               |

### Light Color Scheme (Fallback)

| Token Role                  | Hex Code  | Jetpack Compose Token          | Usage Description           |
|:----------------------------|:----------|:-------------------------------|:----------------------------|
| **primary**                 | `#006A5D` | `PrimaryLight`                 | Deep teal primary fill      |
| **onPrimary**               | `#FFFFFF` | `OnPrimaryLight`               | Text on primary             |
| **primaryContainer**        | `#66FFE6` | `PrimaryContainerLight`        | Low-emphasis teal container |
| **onPrimaryContainer**      | `#00201B` | `OnPrimaryContainerLight`      | Text on primary container   |
| **secondary**               | `#4A6360` | `SecondaryLight`               | Supporting controls         |
| **onSecondary**             | `#FFFFFF` | `OnSecondaryLight`             | Text on secondary           |
| **secondaryContainer**      | `#CCE8E3` | `SecondaryContainerLight`      | Chip container fill         |
| **onSecondaryContainer**    | `#051F1D` | `OnSecondaryContainerLight`    | Text on secondary container |
| **tertiary**                | `#835500` | `TertiaryLight`                | Warning amber               |
| **onTertiary**              | `#FFFFFF` | `OnTertiaryLight`              | Text on tertiary            |
| **tertiaryContainer**       | `#FFDDB5` | `TertiaryContainerLight`       | Amber alert container       |
| **onTertiaryContainer**     | `#2B1700` | `OnTertiaryContainerLight`     | Text on tertiary container  |
| **error**                   | `#BA1A1A` | `ErrorLight`                   | Error red                   |
| **onError**                 | `#FFFFFF` | `OnErrorLight`                 | Text on error               |
| **background**              | `#F8FAF9` | `BackgroundLight`              | Light background            |
| **onBackground**            | `#191C1B` | `OnBackgroundLight`            | Dark body text              |
| **surface**                 | `#F8FAF9` | `SurfaceLight`                 | Surface and app bar         |
| **onSurface**               | `#191C1B` | `OnSurfaceLight`               | Text on surface             |
| **surfaceContainerLowest**  | `#FFFFFF` | `SurfaceContainerLowestLight`  | Pure white insets           |
| **surfaceContainerLow**     | `#F2F4F3` | `SurfaceContainerLowLight`     | Level 1 card                |
| **surfaceContainer**        | `#ECF0EE` | `SurfaceContainerLight`        | Default card                |
| **surfaceContainerHigh**    | `#E6EAE8` | `SurfaceContainerHighLight`    | Highlighted card            |
| **surfaceContainerHighest** | `#E0E4E2` | `SurfaceContainerHighestLight` | Elevated modal              |

---

## 2. Corner Radii & Shapes

Material 3 Expressive shapes:

| Token          | Radius (dp)               | Compose Target              | Usage                                         |
|:---------------|:--------------------------|:----------------------------|:----------------------------------------------|
| **ExtraSmall** | `4.dp`                    | `RoundedCornerShape(4.dp)`  | Badges, tiny status indicators                |
| **Small**      | `8.dp`                    | `RoundedCornerShape(8.dp)`  | Telemetry chips, action buttons, PIN digits   |
| **Medium**     | `12.dp`                   | `RoundedCornerShape(12.dp)` | Metric cards, log stream items                |
| **Large**      | `16.dp`                   | `RoundedCornerShape(16.dp)` | Main dashboard cards, camera overlay panel    |
| **ExtraLarge** | `24.dp`                   | `RoundedCornerShape(24.dp)` | Hero service cards, QR container card         |
| **Full**       | `1000.dp` / `CircleShape` | `CircleShape`               | Status dots, circular camera shutter controls |

---

## 3. Typography Scale (Plus Jakarta Sans / System Sans)

Clean, technical sans-serif typography with tabular numerals for telemetry:

- **Display Small**: `36.sp`, Line Height `44.sp`, FontWeight `SemiBold` (Session uptime, PIN codes)
- **Headline Medium**: `28.sp`, Line Height `36.sp`, FontWeight `SemiBold` (Host node identity)
- **Headline Small**: `24.sp`, Line Height `32.sp`, FontWeight `SemiBold` (Card headers)
- **Title Large**: `22.sp`, Line Height `28.sp`, FontWeight `Medium` (TopAppBar titles)
- **Title Medium**: `16.sp`, Line Height `24.sp`, FontWeight `SemiBold` (Section titles, telemetry
  metrics)
- **Title Small**: `14.sp`, Line Height `20.sp`, FontWeight `Medium` (Card subheaders, chip labels)
- **Body Large**: `16.sp`, Line Height `24.sp`, FontWeight `Normal` (Descriptive texts)
- **Body Medium**: `14.sp`, Line Height `20.sp`, FontWeight `Normal` (Log messages, settings
  details)
- **Body Small**: `12.sp`, Line Height `16.sp`, FontWeight `Normal` (Timestamps, sensor subtext)
- **Label Large**: `14.sp`, Line Height `20.sp`, FontWeight `SemiBold` (Buttons, CTA text)
- **Label Medium**: `12.sp`, Line Height `16.sp`, FontWeight `Medium` (Metric keys, status badges)
- **Label Small**: `11.sp`, Line Height `16.sp`, FontWeight `Medium` (Overlays, live bitrate pills)

---

## 4. Spacing System

- **spaceExtraSmall**: `4.dp`
- **spaceSmall**: `8.dp`
- **spaceMedium**: `16.dp` (Standard screen and card padding)
- **spaceLarge**: `24.dp`
- **spaceExtraLarge**: `32.dp`
