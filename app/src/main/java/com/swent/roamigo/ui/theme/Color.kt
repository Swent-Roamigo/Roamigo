package com.swent.roamigo.ui.theme

import androidx.compose.ui.graphics.Color

// Roamigo brighter palette (proposal #341, "Brighter palette" page of the Figma file): a lagoon
// teal brand, sun and coral accents, and warm cream surfaces. Text pairs meet WCAG AA (4.5:1).
val Lagoon = Color(0xFF0B7A82)
val LagoonPressed = Color(0xFF0B6B72)
val LagoonMist = Color(0xFFE4F4F3)
val LagoonLight = Color(0xFF7ECFD3)
val Sun = Color(0xFFFFB020)
val SunSoft = Color(0xFFFFF1D6)
val SunText = Color(0xFF7A4B00)
val Coral = Color(0xFFF2603E)
val CoralSoft = Color(0xFFFFE9E1)
val CoralText = Color(0xFF9E3216)
val Ink = Color(0xFF1B2A30)
val InkMuted = Color(0xFF4F6168)
val Paper = Color(0xFFFFFFFF)
val PaperSubtle = Color(0xFFF7F0E4)
val Canvas = Color(0xFFFFF8EE)
val CanvasDeep = Color(0xFFEFE6D6)
val Border = Color(0xFFE8DFD0)
val Danger = Color(0xFFC0392B)
val DangerSoft = Color(0xFFFBE4E0)

// Small secondary text. InkMuted now clears 4.5:1 on every surface, so this is the same value; it
// stays as its own name for the places that already ask for it.
val TextSecondaryAa = InkMuted

// Authentication feedback banners from Figma (2394:80 and 2398:85).
val AuthErrorSurface = Color(0xFFFBEAE8)
val AuthErrorBorder = Color(0xFFF0C4BF)
val AuthErrorTitle = Color(0xFF8C1D18)
val AuthErrorBody = Color(0xFF5A3B38)
val AuthNoticeSurface = Color(0xFFF0F1EE)
val AuthNoticeBorder = Color(0xFFDDE0E0)

// Material has no success role; keep this semantic token separate from its accent roles.
val Success = Color(0xFF1F7A4D)
val SuccessSurface = Color(0xFFDFF3E8)

// Something is waiting on the user or the connection, but nothing is wrong yet.
val Warning = Color(0xFFB87819)
val WarningSurface = Color(0xFFFDF3E1)
val WarningBorder = Color(0xFFF0DCB0)

// The user's own position on maps, kept apart from the palette so it never reads as a member.
val MyLocationBlue = Color(0xFF1A73E8)

// Friend avatar colors inspired by the Friends Figma design.
val FriendAvatarBlue = Color(0xFF4676A8)
val FriendAvatarRose = Color(0xFFA85071)
val FriendAvatarGreen = Color(0xFF507F60)

// Closed-vote tie notice from Figma S30 (2398:313).
val VoteTieSurface = Color(0xFFFDF3E1)
val VoteTieBorder = Color(0xFFF0DCB0)
val VoteTieContent = Color(0xFF6B4A0F)
