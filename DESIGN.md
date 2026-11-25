---
name: Whisperbook native reader
register: product
color_strategy: restrained, two themes following the system setting
colors_day:
  bg: '#F3F4EF'
  surface: '#FAFAF6'
  ink: '#1F2421'
  text: '#59615C'
  soft: '#68716B'
  hair: '#DEE0D9'
  leader: '#B4B9B0'
  accent: '#A9792F'
  button_bg: '#262B28'
  button_ink: '#FAFAF6'
colors_night:
  bg: '#000000'
  surface: '#0D0F0E'
  ink: '#EDE9DE'
  text: '#A6A9A1'
  soft: '#8A918A'
  hair: '#232725'
  leader: '#3E4440'
  accent: '#C99A4E'
  button_bg: '#E2DED3'
  button_ink: '#0A0C0B'
cover_cloth: ['#5F7A68', '#5A708A', '#6E5568', '#8A6E3F']
cover_title: '#F6F3EA'
cover_frame: '#C9BC93'
type_family: Literata (platform serif until the font files are added)
---

## Overview
An app for stories, shown with serenity: restraint, generous space, nothing decorative, no extra controls on the reading page. The book stays central. The approved design is five screens: Your stories, a chapter being read, Who is speaking?, Contents, and The people in this story. What the earlier interface offered and the design has no screen for is split by whom it belongs to: what belongs to one story (its narration, chapters read aloud, changes, cleanup review, people not met yet, long-book parts) is on This story, reached from the reading page beside Contents and People; what belongs to the whole app (models, the companion) is behind one quiet Settings entry on the shelf, and the saved books are in the Library, its own entry beside Settings (the owner, 2026-11-23, 1.5.42). The model packs have pages of their own under Settings, listed like extensions (on this phone, available, not for this phone), each with its own page, so packs can later arrive as plugins. The reading page's third word is a navigation link like the other two, not a control; it is a deviation from "no extra controls" to be confirmed by the owner (1.2.7, ported in 1.5.24). Asked by the owner (2026-11-23, 1.5.42), the reading page also shows the story's chapters as a row of quiet chips under its top bar (a tap starts listening there, with Undo), and its text scrolls slowly with the voice, keeping the point being spoken on a reading line about a third of the way down, instead of jumping each sentence to the top.

## Colors
Named roles only; the values are in `ui/Palette.kt` and nowhere else. `ink` is the strongest text, titles and the sentence being spoken; `text` is reading text that is not being spoken; `soft` is secondary text. `accent` is used for three small things: the mark in the margin, the bookmark ribbon and the underline of a link. Night is true black, and nothing larger than a button is lit. Covers keep their cloth colours in both themes. Text stands at least 4.5:1 against its ground in both themes (checked by `ThemeContrastTest`).

## Typography
One family for reading text and interface. Display 32/40 medium; sheet title 26/34 medium; book title 22/28 medium; reading text 19/32 regular; row titles 17 to 19; interface 16 and 15; secondary 14/20. No italics except a person the story has not named yet. Every size is in sp and follows the system font size; all of it is decided in `ui/Type.kt`.

## Marks
The sentence being spoken is told by ink strength and by a 3 by 14 dp accent mark in the left margin beside its first line; the listener's chapter in Contents and the person speaking now carry the same mark and a heavier title. Nothing is signalled by colour alone.

## Components
A hairline, a dotted leader, a link with an accent underline, one filled button per screen, a sheet with a round top that does not dim the page, a short bar for Undo and for problems. Touch targets are at least 48 dp. Covers are drawn in code (cloth chosen stably from the book's id, a thin frame, the title, a ribbon once the story is started), since books carry no cover art.

## Do's and Don'ts
- Keep the text visible during preparation and playback.
- Say the state in words; states come from the plumbing, never from the interface's guess.
- A long step says what it is doing and how far it has come: the page or chapter of how many, a thin line, and roughly how long is left once the step has run long enough to tell. Where nothing can be counted, say the step and no more.
- A gesture always has a visible alternative.
- Touch and hold on a sentence opens its menu after 250 ms, shorter than the system's hold (the owner, 2026-11-23); moving the finger still scrolls.
- Motion follows the system: with animations turned off, the reading page moves once per sentence instead of gliding.
- No confirmation for what can be undone: act, then offer Undo.
- No literal colour, size or font in a screen.
