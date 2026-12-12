# Aura Design System & Visual Identity

This document defines the official visual identity, color tokens, and CSS background rules for **AuraWeb** and the Aura ecosystem.

## Color Tokens

Extracted from the original Aura visual identity (`Aura/internal/web/ui/app.css`):

```css
:root {
  /* Canvas & Background Gradients */
  --bg-left: #062922;       /* top left */
  --bg-mid: #072722;        /* top centre */
  --bg-right: #082922;      /* top right */
  --canvas-top: #072722;
  --canvas-bottom: #0d0d0f; /* the whole bottom edge */

  /* Cards & Surface Elements */
  --card: #322d2a;          /* cards: warm dark brown */
  --card-hi: #3a3430;       /* a card's lit top edge, menus over cards */
  --nav: rgba(0, 0, 0, 0.22); /* a surface inside a card */
  --glass: rgba(255, 255, 255, 0.07);
  --glass-line: rgba(255, 255, 255, 0.09);
  --pill: rgba(255, 255, 255, 0.07);
  --pill-hover: rgba(255, 255, 255, 0.13);
  --circle: rgba(255, 255, 255, 0.04);

  /* Accents & Brand Palette */
  --accent: #ff7a1a;        /* Aura orange */
  --brand: #ff8a33;
  --on-accent: #ffffff;
  --text: #ffffff;
  --text-2: #b3aca6;        /* secondary text, warm grey */

  /* Status Indicators */
  --green: #3ccf7a;
  --red: #ff5a64;
  --radius: 24px;
}
```

## Background Gradients

### Global Body Background

```css
body {
  background: linear-gradient(180deg, rgba(13,13,15,0) 0%, rgba(13,13,15,.55) 45%, var(--canvas-bottom) 92%), linear-gradient(90deg, var(--bg-left) 0%, var(--bg-mid) 50%, var(--bg-right) 100%);
  background-attachment: fixed;
  background-color: var(--canvas-bottom);
}
```

### Cards, Navigation & Headers

```css
.card, .sidebar, .top-header, .wizard-card, .login-card {
  background: radial-gradient(circle 70px at calc(100% + 14px) -6px, var(--circle) 98%, transparent 100%), radial-gradient(circle 4px at calc(100% - 92px) 22px, rgba(255,138,61,.5) 96%, transparent 100%), radial-gradient(circle 3px at calc(100% - 34px) calc(100% - 18px), rgba(92,200,186,.45) 96%, transparent 100%), linear-gradient(165deg, rgba(255,255,255,.05) 0%, rgba(255,255,255,0) 38%), var(--card);
  border: 1px solid var(--glass-line);
}
```
