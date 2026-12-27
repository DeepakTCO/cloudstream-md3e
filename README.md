# Material Stream

**A complete Material 3 Expressive visual redesign of CloudStream.**

Material Stream is an independent Android app and open-source fork of [CloudStream](https://github.com/recloudstream/cloudstream). The goal is to give the entire application a cohesive, polished, modern Material 3 Expressive interface while preserving the capabilities and behaviour that make CloudStream useful.

This is a visual redesign—not a rewrite of the media application.

## Our non-negotiable goal

**Change how the app looks and feels. Do not change what the app can do.**

Existing CloudStream functionality must remain available and work as before. In particular, changes must not remove, disable, replace, or simplify:

- Playback, player controls, supported media formats and playback integrations.
- Extensions, providers, repositories and their compatibility.
- Search, browsing, content details, seasons and episodes.
- Watch history, continue watching, favourites, bookmarks and user library.
- Downloads and their existing management behaviour.
- Settings, preferences, profiles, storage and existing user data.
- Casting, external players, subtitles, audio tracks and other existing integrations.

When redesigning a screen, preserve its state, actions, navigation destinations and business logic. If a visual change risks breaking an existing capability, preserve the capability and choose a safer design.

## Design direction: Material 3 Expressive

The entire app should feel like one thoughtfully designed product—not a redesigned home screen surrounded by unrelated legacy screens.

The visual language should use:

- Material 3 Expressive components, shapes and interaction patterns.
- Clear typography, deliberate hierarchy and comfortable spacing.
- Refined surfaces, cards, buttons, chips, dialogs and bottom sheets.
- Cohesive light and dark themes, with dynamic colour where appropriate.
- Expressive but restrained navigation and meaningful transitions.
- Consistent icons, artwork presentation, loading states and feedback.
- Adaptive layouts that respect different screen sizes and orientations.
- Smooth, efficient motion that respects accessibility and reduced-motion preferences.

The design should be modern, distinctive and cohesive without adding visual clutter.

## Engineering principles

1. **Visual layer first.** Prefer theme, styling, layout and component changes. Do not modify core behaviour to achieve a visual effect.
2. **Preserve existing architecture.** Reuse CloudStream's established state, events, navigation, services and data flows.
3. **No feature regressions by design.** Every existing action and screen must remain reachable and functional after its visual redesign.
4. **Work incrementally.** Audit a screen and its dependencies before changing it; avoid broad rewrites.
5. **Respect compatibility.** Keep existing extension/provider APIs, integrations and stored user data compatible.
6. **Keep the code maintainable.** Use shared design tokens and reusable components rather than one-off styling.
7. **Verify changes honestly.** Run relevant compilation, lint and regression checks when authorised. Never mark work complete merely because code was edited.

UI patterns from other open-source projects may be studied or adapted where their licences permit it. Any adaptation must retain CloudStream's existing functionality and include required attribution and licence notices.

## Current work

The repository is being developed in stages. The current work includes a Thor-inspired navigation and settings presentation, configurable navigation appearance and motion intensity, and the Material Stream application identity and launcher icon.

These changes are under development and must be build-verified and tested on a device before being considered complete. The wider app redesign is not yet complete.

## Build policy

- APK builds are **manual only**.
- Pushing commits must not trigger an APK build.
- Do not dispatch a build unless the project owner explicitly requests it.
- Review the build logs and resolve failures before treating a build as successful.

## Upstream and licensing

Material Stream is an independent fork based on [reCloudStream / CloudStream](https://github.com/recloudstream/cloudstream). It is not the official upstream CloudStream project.

This repository retains upstream code and licences. Review the repository's [LICENSE](LICENSE), applicable third-party notices and upstream licensing terms before redistributing modified builds.

---

**The promise of Material Stream:** the same CloudStream capabilities, presented through a complete, consistent Material 3 Expressive experience.
