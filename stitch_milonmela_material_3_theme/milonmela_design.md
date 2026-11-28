# MilonMela — Material 3 Design System Specification (DESIGN.md)

This document specifies the Material 3 design tokens and theme architecture for **MilonMela** (a
cultural connection, event, and festive celebration app). Designed to map directly into Android
Jetpack Compose (`androidx.compose.material3`).

---

## 1. Color Palette & Roles

MilonMela uses an authentic festive palette inspired by celebration, saffron/vermilion tones, golden
marigold accents, and deep celebratory jewel tones with full Material 3 tonal elevation.

### Light Color Scheme

| Role                        | Hex       | Jetpack Compose Token          | Usage                                                          |
|:----------------------------|:----------|:-------------------------------|:---------------------------------------------------------------|
| **primary**                 | `#9C1A2E` | `PrimaryLight`                 | High-emphasis fill, key actions, top app bar prominent brand   |
| **onPrimary**               | `#FFFFFF` | `OnPrimaryLight`               | Text/icons on primary                                          |
| **primaryContainer**        | `#FFDAD9` | `PrimaryContainerLight`        | Low-emphasis brand containers, active filter chips             |
| **onPrimaryContainer**      | `#40000A` | `OnPrimaryContainerLight`      | Text/icons on primaryContainer                                 |
| **secondary**               | `#75565B` | `SecondaryLight`               | Supporting chips, secondary navigation items                   |
| **onSecondary**             | `#FFFFFF` | `OnSecondaryLight`             | Text/icons on secondary                                        |
| **secondaryContainer**      | `#FFD9DD` | `SecondaryContainerLight`      | Secondary highlighted card fills                               |
| **onSecondaryContainer**    | `#2B1519` | `OnSecondaryContainerLight`    | Text/icons on secondaryContainer                               |
| **tertiary**                | `#904D00` | `TertiaryLight`                | Festive Marigold/Gold accent, badge counters, celebration tags |
| **onTertiary**              | `#FFFFFF` | `OnTertiaryLight`              | Text/icons on tertiary                                         |
| **tertiaryContainer**       | `#FFDCC1` | `TertiaryContainerLight`       | Accent banners, festive celebration alerts                     |
| **onTertiaryContainer**     | `#2E1500` | `OnTertiaryContainerLight`     | Text/icons on tertiaryContainer                                |
| **error**                   | `#BA1A1A` | `ErrorLight`                   | Error states, alerts                                           |
| **onError**                 | `#FFFFFF` | `OnErrorLight`                 | Text/icons on error                                            |
| **errorContainer**          | `#FFDAD6` | `ErrorContainerLight`          | Error banner backgrounds                                       |
| **onErrorContainer**        | `#410002` | `OnErrorContainerLight`        | Text/icons on errorContainer                                   |
| **background**              | `#FCF8F8` | `BackgroundLight`              | Default screen background                                      |
| **onBackground**            | `#201A1A` | `OnBackgroundLight`            | Primary text on screen background                              |
| **surface**                 | `#FCF8F8` | `SurfaceLight`                 | Top/Bottom AppBars, sheets                                     |
| **onSurface**               | `#201A1A` | `OnSurfaceLight`               | Body text on surface                                           |
| **surfaceVariant**          | `#F4DDDD` | `SurfaceVariantLight`          | Outlined card strokes, dividers, passive icons                 |
| **onSurfaceVariant**        | `#524343` | `OnSurfaceVariantLight`        | Secondary/subtitle text                                        |
| **outline**                 | `#857373` | `OutlineLight`                 | Input borders, card stroke                                     |
| **outlineVariant**          | `#D7C1C2` | `OutlineVariantLight`          | Subtle dividers                                                |
| **surfaceContainerLowest**  | `#FFFFFF` | `SurfaceContainerLowestLight`  | Inset cards, search bar fills                                  |
| **surfaceContainerLow**     | `#F7F2F2` | `SurfaceContainerLowLight`     | Elevated cards level 1                                         |
| **surfaceContainer**        | `#F1ECEC` | `SurfaceContainerLight`        | Card defaults, modal sheets                                    |
| **surfaceContainerHigh**    | `#EBE6E6` | `SurfaceContainerHighLight`    | Elevated card level 2                                          |
| **surfaceContainerHighest** | `#E5E0E1` | `SurfaceContainerHighestLight` | Highlighted dialogs, elevated chips                            |

---

### Dark Color Scheme

| Role                        | Hex       | Jetpack Compose Token         | Usage                             |
|:----------------------------|:----------|:------------------------------|:----------------------------------|
| **primary**                 | `#FFB3B4` | `PrimaryDark`                 | High-emphasis fill in dark theme  |
| **onPrimary**               | `#5F1122` | `OnPrimaryDark`               | Text/icons on primary             |
| **primaryContainer**        | `#7E1328` | `PrimaryContainerDark`        | Tone-down brand containers        |
| **onPrimaryContainer**      | `#FFDAD9` | `OnPrimaryContainerDark`      | Text/icons on primaryContainer    |
| **secondary**               | `#E5BDC1` | `SecondaryDark`               | Muted secondary controls          |
| **onSecondary**             | `#43292D` | `OnSecondaryDark`             | Text on secondary                 |
| **secondaryContainer**      | `#5B3F43` | `SecondaryContainerDark`      | Filter pills, chip surfaces       |
| **onSecondaryContainer**    | `#FFD9DD` | `OnSecondaryContainerDark`    | Text on secondaryContainer        |
| **tertiary**                | `#FFB77C` | `TertiaryDark`                | Festive Gold accent in dark theme |
| **onTertiary**              | `#4D2700` | `OnTertiaryDark`              | Text on tertiary                  |
| **tertiaryContainer**       | `#6D3900` | `TertiaryContainerDark`       | Festive highlight container       |
| **onTertiaryContainer**     | `#FFDCC1` | `OnTertiaryContainerDark`     | Text on tertiaryContainer         |
| **error**                   | `#FFB4AB` | `ErrorDark`                   | Dark theme error fill             |
| **onError**                 | `#690005` | `OnErrorDark`                 | Text on error                     |
| **errorContainer**          | `#93000A` | `ErrorContainerDark`          | Dark theme error banner           |
| **onErrorContainer**        | `#FFDAD6` | `OnErrorContainerDark`        | Text on errorContainer            |
| **background**              | `#191112` | `BackgroundDark`              | Deep festival night backdrop      |
| **onBackground**            | `#EBE0E1` | `OnBackgroundDark`            | Primary body text                 |
| **surface**                 | `#191112` | `SurfaceDark`                 | Dark theme app bar & surface      |
| **onSurface**               | `#EBE0E1` | `OnSurfaceDark`               | Body text on surface              |
| **surfaceVariant**          | `#524343` | `SurfaceVariantDark`          | Outlined card borders             |
| **onSurfaceVariant**        | `#D7C1C2` | `OnSurfaceVariantDark`        | Secondary text                    |
| **outline**                 | `#9F8C8D` | `OutlineDark`                 | Border outlines                   |
| **outlineVariant**          | `#524343` | `OutlineVariantDark`          | Subtle dividers                   |
| **surfaceContainerLowest**  | `#130C0D` | `SurfaceContainerLowestDark`  | Low contrast inset areas          |
| **surfaceContainerLow**     | `#21191A` | `SurfaceContainerLowDark`     | Surface level 1                   |
| **surfaceContainer**        | `#261D1E` | `SurfaceContainerDark`        | Card default container            |
| **surfaceContainerHigh**    | `#312729` | `SurfaceContainerHighDark`    | Dialogs, elevated sheets          |
| **surfaceContainerHighest** | `#3C3233` | `SurfaceContainerHighestDark` | High emphasis containers          |

---

## 2. Corner Radii & Shapes

Material 3 uses expressive, organic radii:

| Shape Token    | Radius (dp)               | Jetpack Compose Target      | Common Usage                                    |
|:---------------|:--------------------------|:----------------------------|:------------------------------------------------|
| **ExtraSmall** | `4.dp`                    | `RoundedCornerShape(4.dp)`  | Snackbars, tooltips, tiny badges                |
| **Small**      | `8.dp`                    | `RoundedCornerShape(8.dp)`  | Text fields, chip containers, small cards       |
| **Medium**     | `12.dp`                   | `RoundedCornerShape(12.dp)` | Event feed cards, dialogue cards                |
| **Large**      | `16.dp`                   | `RoundedCornerShape(16.dp)` | Nav drawer items, bottom sheets top corners     |
| **ExtraLarge** | `28.dp`                   | `RoundedCornerShape(28.dp)` | Floating Action Buttons, banner hero containers |
| **Full**       | `1000.dp` / `CircleShape` | `CircleShape`               | User avatars, pill buttons, filter chips        |

---

## 3. Typography Scale (Material 3 Spec)

Font Family recommended: **Inter** or **Plus Jakarta Sans** for Latin characters, paired with **Hind
Siliguri** or **Noto Sans Bengali** for multilingual celebration text.

| Material 3 Role     | Size    | Line Height | Weight         | Tracking   |
|:--------------------|:--------|:------------|:---------------|:-----------|
| **Display Large**   | `57.sp` | `64.sp`     | Regular (400)  | `-0.25.sp` |
| **Display Medium**  | `45.sp` | `52.sp`     | Regular (400)  | `0.sp`     |
| **Display Small**   | `36.sp` | `44.sp`     | Regular (400)  | `0.sp`     |
| **Headline Large**  | `32.sp` | `40.sp`     | SemiBold (600) | `0.sp`     |
| **Headline Medium** | `28.sp` | `36.sp`     | SemiBold (600) | `0.sp`     |
| **Headline Small**  | `24.sp` | `32.sp`     | SemiBold (600) | `0.sp`     |
| **Title Large**     | `22.sp` | `28.sp`     | Medium (500)   | `0.sp`     |
| **Title Medium**    | `16.sp` | `24.sp`     | Medium (500)   | `0.15.sp`  |
| **Title Small**     | `14.sp` | `20.sp`     | Medium (500)   | `0.1.sp`   |
| **Body Large**      | `16.sp` | `24.sp`     | Regular (400)  | `0.5.sp`   |
| **Body Medium**     | `14.sp` | `20.sp`     | Regular (400)  | `0.25.sp`  |
| **Body Small**      | `12.sp` | `16.sp`     | Regular (400)  | `0.4.sp`   |
| **Label Large**     | `14.sp` | `20.sp`     | SemiBold (600) | `0.1.sp`   |
| **Label Medium**    | `12.sp` | `16.sp`     | Medium (500)   | `0.5.sp`   |
| **Label Small**     | `11.sp` | `16.sp`     | Medium (500)   | `0.5.sp`   |

---

## 4. Spacing System

Standard 4dp/8dp grid tokens:

- **spaceExtraSmall**: `4.dp`
- **spaceSmall**: `8.dp`
- **spaceMedium**: `16.dp`
- **spaceLarge**: `24.dp`
- **spaceExtraLarge**: `32.dp`
- **spaceDoubleExtraLarge**: `48.dp`
