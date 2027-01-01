# moemo Project Guidelines (AI & Contributor Rules)

## UI Component Standardization (Mandatory)

- **ALL UI components in this project MUST use `nsh-m3` (Material 3 Expressive) components.**
- Never hand-roll custom buttons, switches, checkboxes, dialogs, menus, tabs, app bars, text fields, sliders, cards, list items, dividers, chips, or icons using raw `<View>` / `<Text>` when an equivalent component exists in `nsh-m3` or `nsh-m3/icons/*`.
- Always import Material 3 components from `"nsh-m3"` (e.g., `AppBar`, `Button`, `IconButton`, `Card`, `ListItem`, `Switch`, `Checkbox`, `Dialog`, `Menu`, `Tabs`, `Tab`, `NavigationRail`, `NavigationRailItem`, `TextField`, `Slider`, `Chip`, `Divider`, `Snackbar`, `Text`, `Icon`, `useTheme`, `ThemeProvider`, etc.) and Material Symbols icons from `"nsh-m3/icons/*"`.
- Use theme tokens from `useTheme()` (`scheme.surface`, `scheme.surfaceContainer`, `scheme.surfaceContainerHigh`, `scheme.onSurface`, `scheme.onSurfaceVariant`, `scheme.primary`, `scheme.onPrimary`, `scheme.primaryContainer`, `scheme.onPrimaryContainer`, `scheme.outlineVariant`, etc.) instead of hardcoded colors.

## Navigation & Motion Guidelines

- Use NSH's native interruptible motion APIs (`createMotion`, `createAnimatedValue` with spring physics) and Android predictive back (`BackHandler.on("progress", ...)`) for page transitions, sub-page push/pop stacks, and gesture-driven back animations so animations can be smoothly interrupted mid-flight without snapping.

## Architecture Notes

- Framework: Longbridge NSH (`nsh` 0.12.0+) with TypeScript / JSX.
- Native extension: `ext/moemo-overlay` (Rust) + `android/overlay` (Kotlin AAR staged to `android/libs/moemo-overlay.aar`).
- Categories vs. Favorites / Recent: `收藏` (Favorites) and `最近` (Recent, max 30 items, updated on fill and flushed on overlay close) are independent of normal categories.
