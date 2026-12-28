# Extra screens

The app adds a few screens and options to SillyTavern's page. Most come from
[TauriTavern](https://github.com/Darkatse/TauriTavern) 2.5.1 (AGPL-3.0, like this app). TauriTavern changes
SillyTavern's own files for them. Here they are separate files that the app serves and loads into the page, so
updating SillyTavern inside the app doesn't remove them, and one switch turns them off.

## How they get into the page

1. `MainActivity` answers requests for `/jiuguan-ui/<file>` on SillyTavern's own address from `assets/ui/`
   (`ScreenFiles.kt` decides what counts as one of these files). Everything else goes to SillyTavern.
2. `assets/taverndroid.js` runs before the page. On SillyTavern's main page only, and only when **Extra Screens** is on
   in the app's settings, it sets the classes that the first paint needs and adds `ui.css` and `main.js`.
3. `main.js` waits for SillyTavern's `APP_READY` and installs each part. A part that fails is reported in the console and
   leaves the others alone; `<html data-jg-screens>` says `ready` or what is missing.

| File in `assets/ui/` | What it does | From TauriTavern |
| --- | --- | --- |
| `settings.js` | App Settings screen, in ☰ and in User Settings | `scripts/tauri/setting/` |
| `themes.js` | Theme per character, group or chat; day and night theme and wallpaper; sends the theme's colours to the app | `scripts/power-user.js`, `scripts/theme-binding-policy.js`, `tauri/main/services/dynamic-theme/` |
| `editor.js`, `editor.bundle.js` | Full-screen message editor with undo, redo, find and copy | `scripts/chat-input-fullscreen-editor.js`, `scripts/tauri/codemirror-editor.js` |
| `thin.js` | Menu thinning | own, see below |
| `shortcuts.js` | Quick access in the wand menu | `scripts/tauri/setting/extension-menu-shortcuts.js` |
| `extras.js` | Full-screen switch, time to first token and token rate, message box out of the way while editing | `scripts/message-generation-info.js`, `scripts/chat-input-focus.js` |
| `ui.css` | Styles, light chat thinning, OLED background, chat list in full height | `style.css`, `css/`, `settings-app.css` |

`editor.bundle.js` is built from `tools/ui-editor` (`npm ci && npm run build`).

Options for this phone are in the page's local storage (`jiuguan:screens`). Options that belong to the user are in
SillyTavern's settings (`extension_settings.jiuguan_app`), a chat's theme in the chat's metadata (`theme`, as in
TauriTavern), so backups carry them.

## Thinning

**Light chat thinning** is TauriTavern's: `content-visibility: auto` for all messages except the last three.

**Menu thinning** replaces TauriTavern's Panel Runtime, which takes closed menus out of the page. SillyTavern and its
extensions still look for those menus, so on unchanged SillyTavern updates to them would get lost. The cost of closed menus
comes from style rules such as `body:has(#extensionTopBar)`: they make the browser search the whole page after every
change. `thin.js` finds these rules, answers each search once, keeps the answer as a class on `<body>` with a
`MutationObserver`, and lets the rule test the class. Rules it can't be sure about stay as they are.

Measured with a 100-message chat, Moonlit Echoes, 384 × 832 and a four times slowed-down desktop CPU: opening the chat 5.8 s →
3.1 s (chat thinning) → 2.5 s (both); layout work when the keyboard opens 454 ms → 208 ms → 117 ms.

## The app's own settings

`SettingsActivity` holds what belongs to the phone and the server. `SettingsUi` draws it like the App Settings screen, in the
colours of the SillyTavern theme in use (`UiColors`). Options are written when **Save** is tapped, so SillyTavern restarts once.
Chat backups, request proxy, Claude prompt cache and keys exposure are SillyTavern's own options; `ConfigYaml` changes just
those lines in `config.yaml` and refuses anything it doesn't understand.

Texts are English, and Chinese on a phone that is set to Chinese (`tr()` in `Words.kt`, `res/values-zh`). The screens inside
SillyTavern are in English only.

Every frame of the page can call the methods of `MainActivity.Bridge`, character cards included. Never add anything there that
reads or changes passwords, backups or server options.
