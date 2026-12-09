# Jira DC 10 GitHub Flavored Markdown (`jira-dc10-markdown`)

[![Jira Data Center](https://img.shields.io/badge/Jira%20Data%20Center-10.7.x%20(Platform%207)-0052CC?logo=jira)](https://github.com/grigorian941/jira-dc10-markdown/releases)
[![Java](https://img.shields.io/badge/Java-17-orange)](https://adoptium.net/)
[![License: MIT](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)

A fast, self-contained, cluster-safe **GitHub Flavored Markdown (GFM)** plugin for **Jira Data Center 10.x (tested on Jira 10.7.4 / Platform 7 / Java 17)** — featuring a GitHub-style editor toolbar, live Split preview, inline `Ctrl+V` screenshot uploads (even inside the **Create Issue** dialog!), interactive checklists, `@` user mentions, `@@` issue attachment picker, and automatic `localStorage` draft backup.

Zero external CDN dependencies — works completely offline in air-gapped enterprise Data Center environments.

---

## Features

### 1. Flexible Integration Modes (works side-by-side with existing plugins)
- **Dedicated Custom Field (`Markdown Field (GFM)`)**: multi-line unlimited text field (`customfieldvalue.textvalue`) that renders GFM out of the box without manual Field Configuration renderer setup.
- **System & Multi-line Field Renderer (`GFM Markdown Renderer`)**: attach directly to `Description`, `Comment`, or any standard `Text Field (multi-line)`.
- **Wiki Macros (`{markdown}` and `{markin}`)**: render GFM blocks inside standard Jira Wiki Renderer fields (including backward compatibility for legacy `{markin}` blocks).
- **Hybrid `⇄ MD → Jira Wiki` Helper**: optional one-click Markdown-to-Wiki converter button on standard Jira Wiki textareas for legacy projects.

### 2. Modern GitHub-Style Markdown Editor
- **Full Formatting Toolbar & Shortcuts**: `H1`–`H3`, **Bold** (`Ctrl+B`), *Italic* (`Ctrl+I`), ~~Strikethrough~~, bullet/numbered lists, task checklists (`- [ ]`), blockquotes, collapsible spoilers (`▸ Спойлер` / `:::spoiler Title ... :::` & GitHub `<details><summary>`), inline code, fenced code blocks (with 1-click **Copy** button in view mode), 3×3 GFM table generator, links (`Ctrl+K`), `@` mentions, and built-in cheat sheet (`?`).
- **3 View Modes + Fullscreen**: `Write` | `Split` (side-by-side live server preview) | `Preview` + `Fullscreen` (`Esc` to exit), with mode preference persisted in `localStorage`.
- **Native `Ctrl+Z` / `Ctrl+Shift+Z` Undo/Redo**: all toolbar actions use `execCommand('insertText')` so every formatting action can be undone seamlessly.
- **Smart Editing**: auto-continuation of lists & checklists on `Enter`, indentation with `Tab` / `Shift+Tab`, clean inline wrapping (never splits `**` across trailing newlines), and full support for **Jira 10 Light & Dark themes** (Atlassian Design Tokens).

### 3. Inline Screenshots & Attachments
- **`Ctrl+V` Clipboard Paste & Drag-and-Drop**: paste screenshots directly into text — automatically uploaded to Jira attachments and inserted as `![screenshot-...png](screenshot-...png)`.
- **Works in the Create Issue Dialog too**: backed by a dedicated REST endpoint (`POST /rest/markdown-gfm/1.0/temp-attachment`) using Jira's official `TemporaryWebAttachmentManager` with strict per-project `CREATE_ATTACHMENTS` permission checks — images appear inline immediately in preview and attach permanently upon clicking **Create**.
- **Image Sizing & Lightbox Zoom**: hover over any screenshot in Live Preview, View Issue, or Comments to resize in 1 click (`300 / 500 / 800 / 100%` via `![alt|width=500](file.png)`), full responsive width for legacy Jira `!image.png|thumbnail!` syntax, and click-to-zoom Lightbox (captured cleanly without accidentally triggering Jira Inline Edit).
- **Comments Support (`Comment` Field Renderer)**: compact comment editor mode, `Ctrl+Enter` quick submit, `localStorage` draft backup, in-place interactive checklists & hover image resize inside comments, plus fast O(n) compatibility for legacy Jira Wiki `{code}`, `{noformat}`, and `{quote}` blocks in older comments.

### 4. Mentions, Attachment Picker & Interactive Checklists
- **`@` User Mentions**: built-in user picker (`/rest/api/2/user/picker` with `/rest/api/2/user/search` fallback, Cyrillic & full-name search) inserting `[~username]` safely without colliding with Jira's `mentions-feature`.
- **`@@` Attachment & Screenshot Picker**: type `@@` (or `@@filter`) to browse files already attached to the issue (with image thumbnails and file sizes) — inserts `![img.png](img.png)` for images and `[doc.pdf](doc.pdf)` (auto-resolved to `/secure/attachment/{id}/doc.pdf`) for documents.
- **Interactive Task Checklists (`- [ ]` / `- [x]`)**: toggle checkboxes directly by clicking both in Live Preview and on the View Issue screen (persisted automatically via Jira REST API without opening Inline Edit).
- **Issue Key Auto-Linking**: automatically links `PROJ-123` keys outside code blocks and existing links.

### 5. Draft Protection (Anti-VPN-Drop) & Unsaved Changes Guard
- **Automatic `localStorage` Draft Backup**: saves drafts every 400 ms (14-day retention). If VPN drops or a tab is closed accidentally, a recovery banner (`Restore` / `Dismiss`) appears the next time the field is opened.
- **Unsaved Changes Prompt**: clicking outside an edited Inline Edit field displays a clean `Save / Discard / Continue` dialog, plus `beforeunload` tab-close protection.

---

## Architecture & What It's Based On

This project was originally inspired by the legacy 2012 Atlassian Labs ShipIt experiment (`atlassian-jira-markdown-plugin` / [`abhs26/JIRA-Markdown`](https://github.com/abhs26/JIRA-Markdown)), which targeted Jira 5–7 and relied on PageDown (2012) and the removed Java `Nashorn` (`javax.script`) engine.

**`jira-dc10-markdown` is a complete ground-up rewrite for Jira Data Center 10.x (Platform 7 / Java 17):**
- **Backend Markdown Engine**: [`commonmark-java 0.22.0`](https://github.com/commonmark/commonmark-java) with GFM extensions (`gfm-tables`, `gfm-strikethrough`, `task-list-items`, `autolink`) — thread-safe and cluster-ready.
- **AST-Safe Jira Integration**: custom CommonMark AST transformer (`JiraAstTransformer`) that resolves attachments, `[~mentions]`, `!legacy|thumbnail!` images, and `KEY-123` links without ever corrupting fenced/inline code blocks.
- **XSS Security**: [`JSoup 1.17.2`](https://jsoup.org/) `Safelist` HTML sanitization + strict `ProjectPermissions.BROWSE_PROJECTS` / `CREATE_ATTACHMENTS` enforcement in REST endpoints + Platform 7 `<velocity-allowlist>` & `@HtmlSafe`.
- **OSGi / Platform 7 Wiring**: `atlassian-plugins-osgi-javaconfig` (JavaConfig Spring beans), compiled against `com.atlassian.jira:jira-api-bom:10.7.4` (`platform-public-api:7.3.19`) with AMPS `9.14.0`.

---

## Installation (Jira Data Center 10.x)

1. Download the latest pre-built `.jar` from **[Releases](https://github.com/grigorian941/jira-dc10-markdown/releases)** (e.g. `jira-markdown-dc10-1.2.0.jar`).
2. In Jira, go to **Administration (⚙️) → Manage apps → Manage apps → Upload app** and upload the `.jar`.
3. Enable in one of two ways:
   - **As a Custom Field:** **Issues → Custom fields → Add custom field → All → `Markdown Field (GFM)`**.
   - **As a Field Renderer (Description / Comment / Text fields):** **Issues → Field configurations → Renderers → `GFM Markdown Renderer`**.

---

## Building from Source

Requires **JDK 17** and **Maven 3.9+**.

```bash
mvn -s settings.xml clean test package
```

The installable OSGi plugin artifact is generated at:
```text
target/jira-markdown-dc10-1.2.0.jar
```

---

## Contributing & Newer Jira Versions

**PRs and Issues are very welcome!**

This plugin is tested on **Jira Data Center 10.7.4 (Platform 7)**. If you need to adapt or test it for **newer Jira Data Center versions (`10.8+`, `11.x` / Platform 8 Jakarta EE 9+)**, or want to contribute new features (e.g., Mermaid diagrams, LaTeX math, custom templates), feel free to open an Issue or submit a Pull Request!

---

## Кратко на русском

Современный бесплатный Markdown-плагин (GFM) для **Jira Data Center 10.x** (проверен на `10.7.4`), созданный как быстрая и удобная замена устаревшим редакторам:
- Тулбар как в GitHub (`H1–H3`, жирный/курсив/списки/таблицы/код), режимы `Редактор / Split / Превью / На весь экран`, полноценный `Ctrl+Z`.
- Вставка inline-скриншотов по `Ctrl+V` и Drag & Drop — **и в существующих задачах, и прямо в окне создания новой задачи**, ресайз в 1 клик, Lightbox-зум без открытия Inline Edit.
- Интерактивные кликабельные чек-листы `- [ ]` / `- [x]`, упоминания людей через `@` и вставка прикреплённых файлов/скринов задачи через `@@`.
- Авто-бэкап черновиков в `localStorage` (спасает при отвале VPN или закрытии вкладки) и диалог подтверждения при клике мимо несохранённого поля.
- Готовый `.jar` доступен во вкладке **[Releases](https://github.com/grigorian941/jira-dc10-markdown/releases)**. Буду рад PR и Issue для поддержки более свежих версий Jira DC!
