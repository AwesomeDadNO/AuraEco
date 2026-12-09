# Aura Design System & Visual Identity

This document defines the official visual identity, color tokens, and CSS background rules for **AuraWeb** and the Aura ecosystem.

## Color Tokens

```css
:root {
  /* Canvas & Background Gradients */
  --canvas-bottom: #0d0d0f;
  --bg-left: #101216;
  --bg-mid: #14171d;
  --bg-right: #111318;

  /* Cards & Surface Elements */
  --card: #181b22;
  --circle: rgba(255, 140, 0, 0.08);
  --card-bg: var(--card);
  --card-border: rgba(255, 255, 255, 0.08);
  --tile-bg: #1f232b;

  /* Accents & Brand Palette */
  --accent: #ff8c00;
  --text-main: #f5f5f5;
  --text-muted: #9aa0a6;

  /* Status Indicators */
  --status-active: #22c55e;
  --status-warn: #f59e0b;
  --status-danger: #ef4444;

  /* Navigation & Sidebar */
  --sidebar-bg: #0d0e11;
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

### Cards & Container Panels

```css
.card {
  background: radial-gradient(circle 70px at calc(100% + 14px) -6px, var(--circle) 98%, transparent 100%), radial-gradient(circle 4px at calc(100% - 92px) 22px, rgba(255,138,61,.5) 96%, transparent 100%), radial-gradient(circle 3px at calc(100% - 34px) calc(100% - 18px), rgba(92,200,186,.45) 96%, transparent 100%), linear-gradient(165deg, rgba(255,255,255,.05) 0%, rgba(255,255,255,0) 38%), var(--card);
  border: 1px solid var(--card-border);
  border-radius: 16px;
}
```
