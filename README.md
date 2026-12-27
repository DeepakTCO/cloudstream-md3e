# CloudStream MD3E

**A full-app Material 3 Expressive redesign of CloudStream.**

CloudStream MD3E is an independent UI and experience project built on the open-source [CloudStream](https://github.com/recloudstream/cloudstream) codebase. The goal is to evolve the entire app into a polished, cinematic and expressive media centre—not simply reskin one screen.

The project combines a modern Android experience with the flexibility that makes CloudStream powerful: its extension-based provider system, playback engine, library, watch history and existing integrations.

> **Project status:** This repository is in active development/planning. The features and screens described below are the target direction, not a claim that every feature is already implemented. Builds are intentionally manual while the redesign is underway.

---

## Vision

Create a premium entertainment experience with the visual quality and interaction design of a modern streaming app, while retaining CloudStream's open, configurable and extension-driven foundation.

The design direction is **Material 3 Expressive (M3E / MD3E)**:

- Strong visual hierarchy, expressive typography and generous spacing.
- Rounded, tactile surfaces and artwork-led layouts.
- Dynamic colour where supported, with carefully designed light and dark themes.
- Fluid, meaningful transitions and motion.
- Expressive bottom navigation and adaptive layouts.
- Consistent components and interaction patterns across the whole app.

The interface should feel cohesive from the first launch to browsing, playback, managing extensions and changing advanced settings.

## Product principles

1. **Redesign the whole experience.** Every major screen should belong to the same design system; the home screen must not be the only redesigned area.
2. **Preserve CloudStream's capabilities.** Do not sacrifice existing functionality for visual changes.
3. **Keep the core reliable.** Reuse and protect the existing media engine, provider/extension system, playback behaviour and integrations wherever practical.
4. **Make it adaptive.** Design for phones, tablets and TV-sized screens rather than stretching a phone layout.
5. **Make motion purposeful.** Animations should feel smooth and responsive, including on high-refresh-rate displays, without compromising performance.
6. **Stay maintainable.** Prefer shared components, a central theme and clear state-driven UI over duplicated screen-specific implementations.
7. **Keep upstream in view.** Track useful upstream CloudStream fixes and improvements and integrate them where compatible with this fork's direction.

## Target experience

The following is the intended product scope. Items are planned unless explicitly marked as implemented in the code.

### 1. Home and discovery

- Artwork-first home screen with a prominent, full-width featured title.
- Clear content sections and expressive horizontal carousels.
- Continue Watching and recently watched content.
- Personal watchlist and saved content.
- Discover and browse content from installed extensions.
- Loading, empty, error and offline states designed as part of the experience.

### 2. Search and browsing

- Dedicated search experience with useful filters and content categories.
- Clear separation between search results, providers and content details.
- Fast navigation between results without losing the user's place.
- Consistent poster, landscape and backdrop artwork treatments.

### 3. Media details

- Immersive backdrop and poster presentation.
- Prominent Play / Watch actions and Watchlist controls.
- Clear metadata chips, synopsis and supporting information.
- Cast and related information where supplied by the provider.
- Season and episode browsing for series.
- Recommendations and related titles.
- Proper loading, unavailable-source and provider-error states.

### 4. Playback experience

- A redesigned, expressive player that keeps playback controls easy to reach.
- Animated seeking and clear playback progress.
- Brightness and volume gestures where supported.
- Dedicated subtitle and audio-track selection sheets.
- Playback speed and track controls.
- Next-episode flow and episode information.
- Picture-in-picture and landscape support.
- Preserve the existing playback engine and supported playback capabilities.

### 5. Live TV and guide

- A dedicated Live TV browsing experience.
- Channel discovery and channel-focused playback.
- Electronic Programme Guide (EPG) where source data is available.
- Clear current/next programme information and navigation.

### 6. Library and personal activity

- A unified library for saved and bookmarked content.
- Continue Watching and watch-history views.
- Calendar-style view for episode or release activity where data is available.
- Preserve existing watch history and user data during UI migration.

### 7. Downloads

- A dedicated downloads area.
- Download progress, status and storage information.
- Clear actions for managing completed, active and failed downloads.
- Retain existing download behaviour and constraints.

### 8. Extensions and providers

- A first-class extension/add-on management experience.
- Browse, install, update and remove extensions.
- Clear provider/source information and error states.
- Preserve compatibility with CloudStream's existing extension ecosystem and repository configuration.

### 9. Profiles and integrations

- Profile selection and profile-aware experiences.
- Preserve existing profile data and behaviour.
- Keep supported integrations, casting and external playback options accessible.
- Make integration status and configuration understandable.

### 10. Settings

- A reorganised settings experience with clear categories.
- Preserve existing settings and advanced configuration options.
- Consistent controls, descriptions and feedback.
- Theme, appearance, playback, subtitles, downloads, extensions and integration settings should feel like parts of one system.

## Design system

The app should use a shared Material 3 Expressive design foundation rather than styling each screen independently.

- **Theme:** centralised colour schemes, typography, shapes and component defaults.
- **Dynamic colour:** support Material You dynamic colours where available, with intentional fallback palettes.
- **Light and dark:** both modes should be designed and maintained.
- **Components:** reusable cards, buttons, chips, sheets, dialogs, navigation elements and media artwork components.
- **Motion:** consistent transitions, gestures and animation guidelines.
- **Responsive layouts:** adaptive navigation and content arrangements for phones, tablets and TV.
- **Performance:** prioritise smooth scrolling and transitions on 60 Hz, 90 Hz and 120 Hz displays, while respecting device capabilities and accessibility settings.

## Engineering direction

The redesign should be built incrementally on top of the existing CloudStream project.

- Keep the existing playback and media infrastructure working.
- Preserve extension APIs and compatibility wherever possible.
- Preserve settings, profiles, bookmarks, watch history and other user data.
- Prefer state-driven UI and reusable Compose components for redesigned surfaces.
- Keep UI changes separated from core playback/provider logic where practical.
- Avoid unnecessary rewrites of stable systems.
- Review upstream changes regularly and selectively bring in compatible fixes and improvements.

A visual redesign is not complete if it breaks a feature that existed before it.

## Development roadmap

The work will proceed in stages so that the app remains usable and regressions can be caught early.

- [ ] Establish the MD3E theme, typography, colour, shape and motion foundations.
- [ ] Build shared navigation and reusable UI components.
- [ ] Redesign the home, discovery and search experience.
- [ ] Redesign media details, seasons and episode browsing.
- [ ] Redesign the playback interface without replacing the media engine.
- [ ] Bring the library, watch history and downloads into the new design.
- [ ] Redesign extensions, providers and repository management.
- [ ] Redesign profiles, integrations and settings.
- [ ] Refine Live TV and EPG experiences.
- [ ] Test adaptive layouts, accessibility, performance and feature parity.
- [ ] Review and integrate compatible upstream improvements.

Progress should be reflected in the code and verified builds; roadmap checkboxes should only be marked complete when the corresponding work is actually implemented and tested.

## Building

This is an Android/Kotlin Gradle project.

The repository includes a GitHub Actions workflow for a prerelease debug APK. Automatic builds on pushes are currently disabled while development is in progress. A build can be started manually from the repository's **Actions** tab when a checkpoint is ready.

## Upstream project and licensing

CloudStream MD3E is based on [reCloudStream / CloudStream](https://github.com/recloudstream/cloudstream). This fork is an independent redesign effort and is not the official upstream CloudStream project.

Please review the repository's [LICENSE](LICENSE) and upstream licensing terms when using, modifying or redistributing the code.

---

**The goal:** keep everything that makes CloudStream capable, and give the entire app a coherent, modern Material 3 Expressive experience.
