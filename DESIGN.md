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
An app for stories, shown with serenity: restraint, generous space, nothing decorative, no extra controls on the reading page. The book stays central. The approved design is five screens: Your stories, a chapter being read, Who is speaking?, Contents, and The people in this story. What the earlier interface offered and the design has no screen for lives behind one quiet Settings entry.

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
- A gesture always has a visible alternative.
- No confirmation for what can be undone: act, then offer Undo.
- No literal colour, size or font in a screen.
