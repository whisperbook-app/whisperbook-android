---
name: Whisperbook native reader
register: product
color_strategy: restrained
colors:
  background: '#FAF7F0'
  text: '#272E2B'
  secondary: '#5F6861'
  primary: '#34665B'
  selection: '#E1ECE5'
  outline: '#D8DCD3'
spacing_dp: [4, 8, 12, 16, 24, 28, 32, 48]
corner_radius_dp: 16
---

## Overview
A reader at a kitchen table in morning light, alternating between a page and headphones. The book stays central. Apple Books' legible reading measure, a paperback's generous margins, and Android's familiar system controls anchor the direction. Product scope is native reader-first EN/FR import → text → listening, passage voice/speaker choices and truthful preparation readiness. The approved direction does not need a second design approval.

## Colors
Warm paper and ink carry the page. Green marks the primary action and the sounding passage. Secondary text stays dark enough to read. A muted clay surface carries recoverable errors alongside explanatory text.

## Typography
Android sans for controls and status, platform serif at 21sp/34sp for the book. Font scale follows the device setting. Titles use a modest 30sp/37sp hierarchy. Long book names wrap and long voice names truncate only inside their controls.

## Elevation
Flat reader surface, hairline separators, no decorative shadows. A native bottom sheet contains contextual passage choices. Playback uses one quiet fixed dock above the system navigation inset.

## Components
Native Material3 buttons, chips, list rows and modal sheets. Touch actions are at least 48dp. The import state preserves its button shape while busy; errors retain reading access and offer retry. Preparation comes from worker progress, and ready audio comes from adopted durable artifacts. Long press opens passage choices; tapping an available sentence seeks playback. Notifications and audio focus use Media3.

## Do's and Don'ts
- Keep the text visible during preparation and playback.
- Name the current state in words; color alone never carries readiness.
- Preserve original source anchors and surface unsupported formats or missing voices.
- Keep model identifiers, hashes and execution details out of the reading flow.
- Avoid card grids, decorative animation and generated book covers.
