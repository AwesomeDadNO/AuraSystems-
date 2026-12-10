# Changelog

## [Unreleased]

### Added

- Add TMDB discovery rows with Norwegian subscription availability, personalized recommendations, weekly rankings, highly rated titles, studio collections, and music documentaries. Use verified Plex and Jellyfin episode markers when supplied by the active media server.

- AuraBox adds profile-scoped Smart Playback options and shared episode actions. Explicit VLC chapter labels enable intro, recap, and terminal credits actions. Android TV and Android mobile use actual playback completion for next-episode handling. Existing profile preferences require no migration.

### Fixed

- Keep TV navigation focused on the selected destination. Next Episode remains visible with a countdown at the actual end when verified credits are unavailable.

- AuraOS TV focuses the hero when entering Home and keeps focus on stable hero controls as artwork rotates. Compact AuraAmp transport includes Next Track.

### Changed

- Use portrait posters for the desktop home library shelves and show a dedicated, titled My List shelf.

- AuraBox desktop has the same menu and AuraAmp design choices as TV while retaining its sidebar. AuraAmp widgets appear below the desktop hero while the companion reports a playback session.

- AuraOS TV names the top menu AuraOS and adds per-profile preferences for destination labels and AuraAmp widget layout. The compact AuraAmp layout includes play/pause, current track, next track, and playlist cards, shown only while AuraAmp reports a playback session.

- AuraBox TV places the AuraAmp widgets below the home hero and shows them while the existing companion reports a playback session. Settings exposes the existing profile preference as a switch. No preference migration is needed.

- The AuraBox TV launcher moves its ordered destinations into a scrollable top bar, adds a centered stacked hero, and shows a landscape Continue Watching shelf above the genre selector. Desktop and tablet navigation retain their existing layout. App identifiers and preview signing configuration are preserved.
- The preview build number advances to 106, above the existing Android preview build 105.
