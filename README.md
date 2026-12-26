# Conjure

UI made of content, for Compose Multiplatform: Android, iOS and desktop. Content describes everything on screen as data: text, typography, colours, shapes, buttons, layouts, screens, navigation and what persists, with a different look for each platform if it likes. Conjure draws it with a handful of primitives.

It isn't server-driven UI. A server, a file or a bundle only delivers content, and everything else happens on the device: computing, navigating, persisting and drawing, with no round trips. New content changes the app without a release.

Content lives in an [AnySubscripts](https://github.com/ghosalmartin/AnySubscripts) store and is computed by [Spellbook](https://github.com/ghosalmartin/Spellbook) expressions, so it can read the store, choose, filter and map, and changes on screen as soon as the store does.

This is an early, cut-down version, starting with the UI. It will be split into modules as it grows.

## How it fits together

- **Primitives are the only UI in code.** They lay out and paint, and know nothing about any app.
- **Components are templates in content.** Any type that isn't a primitive is a component whose template is in the store at `ux.<platform>.<type>`, or for a type a platform doesn't define for itself, `ux.common.<type>`. The template is computed with the component as `item`, and what it computes to is drawn: primitives, or more components. A button, a card, a tab bar and the app itself are all content.
- **The theme is data.** Tokens at `themes.common`, with `themes.<platform>` over them, section by section, and `themes.overrides` over both, for choices made while the app runs. Wherever a primitive takes a colour, size, shape or text style, it takes the value or a token's name.
- **Actions are data.** `onTap` is a plain map such as `{"do": [{"set": "session.tapped", "to": "Play"}, {"open": "detail/42"}]}`, computed when tapped, with what was tapped as `item`. Steps are `set`, `add` and `remove` (lists, counted by a key, as a basket), `track`, `emit`, `send`, `media`, `pay`, forms', navigation, the platform's and the app's own, and any step may have an `if`. An action with `when` waits until it is true, which may be long after, unless `discard` turns true first.

## Navigation

Every screen is addressed by a link, such as `detail/42?from=rail`, and navigation is links in the store:
- `session.tab`, and `session.stacks.<tab>`, each tab's entries over its screen, `{link, pattern, screen, with, present, transition}`, kept when you switch tabs;
- `session.stack`, `session.link`, `session.screen` and `session.with`: the current tab's stack, the top entry's link, the screen showing under any sheet or dialog, and the top entry's arguments.

Content maps links to screens at `nav.links`, the first match winning:

```json
{"path": "detail/{id}", "screen": "detail", "present": "sheet", "transition": "slideUp",
 "tab": "home", "stack": ["category/{category}"],
 "guard": {"if": {"{returns}": {"from": ["session", "user"]}}, "else": "signin?next=detail/{id}"}}
```

- **Arguments:** `{name}` captures a segment; the captures and the query are the screen's `with`.
- **Tabs:** `"tab": true` makes a pattern a tab, `{"path": "tab/{name}", "tab": true}`; a tab's name puts a screen in that tab.
- **Stack:** links put under the screen when it's opened from outside the app or with `root`, so back from a deep-linked detail goes to its parent.
- **Guard:** `if` is computed with the arguments and `link` as `item`; unless it's true, `else` is opened instead.
- **Without a pattern:** `tab/<name>` is a tab, and `<screen>?query` is the screen of that name, either only if it has a template and no pattern names it (`tab/{name}` checks its name the same way): a screen a pattern names is reached only through that pattern and its guard, so `detail?id=42` can't step round the guard of `detail/{id}`. Anything else emits `link.unmatched` and shows the screen `nav.notFound` names.

| Step | Does |
|---|---|
| `{"open": "detail/42", "with": {…}}` | Pushes what the link resolves to; `with` adds arguments that aren't text. |
| `{"open": link, "replace": true}`, `"root": true`, `"present": "sheet"`, `"transition": …` | Replaces the top entry, clears the stack first, or presents it. |
| `{"open": "tab/home"}` | Switches tab; opening the current tab pops it to its screen. |
| `{"back": true}`, `{"dismiss": true}` | Removes the top entry; dismiss removes every sheet and dialog on top. |
| `{"popTo": "detail/{id}"}` | Goes back to the last entry of that link, pattern or screen. |
| `{"root": true}` | Clears the tab's stack. |

`push`, `replace` and `tab` still work, making a link from the screen's pattern. Navigation goes one step at a time, so a link arriving from outside as a tap navigates can't undo it. Every open emits `link.opened`, with `link`, `pattern`, `params` and `source`: `internal`, `external`, `notification` or `restored`. `screen.shown` carries the `link` and `pattern`, so analytics gets the page type and its ids.

Links from outside strip to the same form: `conjure://detail/42` and `https://example.com/detail/42` both open `detail/42`. Platforms hand them to `SystemLinks`, which keeps them until navigation is ready, so a cold start goes where the link says:
- Android: `ConjureAndroid.attach(activity)` in `onCreate` and `ConjureAndroid.intent(intent)` in `onNewIntent`. An intent the system gives again from the recent apps, after the process had ended, is ignored. Only Conjure's own notifications, which carry a secret made for each install and kept privately, count as tapped notifications: a link in any other intent's extras, as another app could send, is opened as a link from outside. The gallery's manifest takes `conjure://` and verified App Links for a placeholder host, which needs `https://<host>/.well-known/assetlinks.json`.
- iOS: `ConjureIos.open(url)` from `onOpenURL` and `onContinueUserActivity`. The gallery declares the `conjure` scheme and universal links for a placeholder domain, which needs an `apple-app-site-association` file.
- Desktop: a link given as an argument.

A persisted `session` keeps links: at start they're resolved again against content as it is now, and entries that no longer resolve are dropped, as is a tab content no longer has, for the tab content starts with.

- **Screens:** a screen is drawn as the component of its name, with its arguments and its `depth` as `item`. Going back finds a screen as it was left, scrolled where it was, with its entrances and `onAppear`s done; a screen off every stack is forgotten.
- **Presenting:** sheets and dialogs are drawn over the screen below them. A tap outside one goes back.
- **Transitions:**
  - Built in: `fade`, `slide`, `slideUp`, `scale` and `none`.
  - Or a name from the theme's `transitions`, or a spec: `{type, from, duration, easing}`.
  - Chosen in this order: the entry itself, then `nav.screens.<screen>`, then the theme's `transitions.push` (or `transitions.tab` when switching tabs).

## Themes

Every theme is at `themes`, each layer merged deeply over the one below, so a theme says only what it changes:
1. `themes.common`, then `themes.<platform>`;
2. the theme `themes.current` names, after any it `extends`, in turn: `{"extends": "light", "colors": {"accent": "#E8590C"}}`;
3. `themes.overrides`, for what the user chooses, or new content sets, while the app runs.

A component with a `theme` draws itself and everything inside it with that theme, through a composition local, so themes nest. A theme's `components` give components values they don't give themselves, by selector: `"button"` for every button, `"hero button"` for a button anywhere inside a hero. The longer selector wins, and a component's own values win over all of them. A theme's `gradients` are named gradients: `{"colors": [...], "angle": 135, "stops": [...]}`, or `"type": "radial"`.

## Forms and inputs

Every input is bound to a route: it shows what is there, and writes what the person changes back, at once on screen and behind them in the store, so the store catching up never fights the cursor. `bind` is any route; inside a form, `name` keeps the value at `forms.<id>.values.<name>`. Each change performs the input's `onChange` and emits `input.change`, with the input's `id`, and its `value` unless it is secure.

```json
{"type": "form", "id": "signup",
 "rules": [{"field": "email", "message": "Enter an email address",
            "valid": {"{returns}": {"comparison": {"matching": {"first_operand": {"{returns}": {"item": ["value"]}}, "second_operand": "^\\S+@\\S+$"}}}}}],
 "onSubmit": {"set": "account.email", "to": {"{returns}": {"item": ["values", "email"]}}},
 "fields": [
   {"type": "field", "name": "email", "label": "Email", "keyboard": "email", "imeAction": "done", "autofill": "email"},
   {"type": "button", "label": "Create account", "onTap": {"submit": "signup"}}
 ]}
```

- **State:** a form keeps `values`, `errors`, `valid`, `touched`, `attempted`, `submitting` and `submitted` at `forms.<id>`, so content can disable a button until `valid`, or show a summary once `submitted`. Inside a form, an input without an `error` of its own shows the form's error for it once it is touched or a submit was attempted.
- **Rules:** `valid` is computed with `{value, values}` as `item`, so a rule can compare fields. A field with no value yet has no `value`.
- **Steps:** `{"submit": id}` touches every field, puts the keyboard away and checks the rules: it does `onSubmit`, with `{id, values}` as `item`, or focuses the first field in error. A form submits once at a time, so a second tap while `onSubmit` is under way does nothing. `{"reset": id}` puts back the form's `values`. `{"focus": id}` focuses a field, and `{"blur": true}` puts the keyboard away. A field's `imeAction` of `next` moves to the next field.
- **Look:** controls take their colours from the theme, and a field's `box`, `focusBox` and `errorBox` draw it; `themes.*.components.field` styles every field.

## Accessibility

Accessibility is data on every primitive. `label` is what a screen reader says for it, and `a11y` says the rest:

| Value | Does |
|---|---|
| `label` | What is said in place of what is shown. A primitive with a label or a role is read as one thing. |
| `hint` | What a tap does, said after the label. |
| `role` | `button`, `heading`, `image`, `link`, `checkbox`, `switch`, `radio`, `tab` or `dropdown`. |
| `heading` | `true` for a heading, which screen readers can jump between. |
| `hidden` | `true` to hide it and everything in it, as for decoration. |
| `live` | `polite` or `assertive`, to read out changes as they happen. |
| `selected`, `stateDescription` | Its state, as a boolean and in words. |

Text is sized in sp, so it follows the system's text size. The store keeps what the device says at `device`: `darkMode`, `fontScale`, `reducedMotion`, and the window's `windowWidth` and `windowHeight` in dp with its `widthClass`, kept up to date as it rotates or resizes. `themes.current` may be `system`, to follow dark mode with the themes `themes.system` names: `{"dark": null, "light": "light"}`.

## Events

Things happen, and content decides what to do about them. Every component is tracked with nothing added to content:

| Event | When | Also carries |
|---|---|---|
| `app.start` | once a run, for each `Spellbook`, however often it is drawn | `debug` |
| `screen.shown`, `screen.hidden` | what is on top changes | `presented`, `with`, and for hidden, `shownFor` ms |
| `navigate` | a navigation step | `step`, `from` |
| `component.appear` | a component has been at least `events.appear.visible` of itself on screen (0.5) for `events.appear.after` ms (500) | |
| `component.disappear` | it leaves the screen, or goes | `shownFor` ms |
| `component.tap` | a tap inside it performs an action | `action`, `label` (the text tapped), `item` (its data) |
| `error` | a component's template fails, or rules loop | `type`, `message`, and for a loop, `looping`, the event |
| `app.foreground`, `app.background` | the app comes and goes; `app.state` says which. In the background sockets close, keeping their values, and players pause, unless they have `"background": "play"`; both come back with the app | |
| `link.opened`, `link.unmatched` | a link is opened, or matches nothing | `link`, `pattern`, `params`, `source` |
| `notification.permission`, `.token`, `.received`, `.opened` | see Notifications | `status`, `token`, `payload` |
| `content.applied`, `content.rejected` | a delivery of content is checked | `source`, `version`, `routes` or `reasons` |

Component events carry `component` (its type), `id` (its own or its data's), `values`, `path` such as `app/home/rail[2]/poster[5]`, `lineage`, and `index` and `list` inside a list. Every event carries:
- `install`, kept at `events.install` (persist it), `session` for the run, `sequence` and `at`;
- `platform`, and the `device` the app gives, such as OS, model, app version, locale and screen;
- where it happened: `screen`, `tab`, `depth` and `with`;
- what `events.context` computes to, for anything content wants on every event.

Rules at `events.on` say what each event does, with the event as `item`. `on` is a name, a list, a prefix such as `component.*`, or `*`; `if` is an optional condition; `do` is any action:

```json
{"events": {"on": [
  {"on": "*", "do": {"track": {"{returns}": {"item": []}}}},
  {"on": "screen.shown", "if": {"{returns}": {"comparison": {"equal": {"first_operand": {"{returns}": {"item": ["screen"]}}, "second_operand": "paywall"}}}},
   "do": {"set": "seen.paywall", "to": true}}
]}}
```

Conditions are computed as the event happens, in order, and the actions then start in that order and run on their own, in the Spellbook's `scope`: one that waits, for a `when` or a `wait`, holds up no other event, and finishes even if the screen that emitted it has gone. An action's own events go only a few deep, and if one event's rules run more than 50 times in 2 seconds, as only a loop makes them (a rule on `screen.shown` that pushes a screen, say), they are held back until it stops, and `error` says so.

A component's `analytics`, a map, is added to its events and those of every component inside it, the nearest winning: a rail says `{"rail": "Trending"}` once and every poster in it carries it.

Events matching `events.remember` are counted at `events.seen.<name>`, as `{at, times}`, before rules run: content can show something only so often, and persist the counts to keep them across runs.

Apps emit their own with `spellbook.emit(name, properties)`, and content with an `emit` step. Actions run in the provider's scope, so a tap that navigates away still finishes.

## The platform

The platform is steps, events and state, like everything else:

| Step | Does |
|---|---|
| `{"share": {"text", "url", "title"}}` | The share sheet; on desktop, it copies them. |
| `{"copy": text}` | Puts text on the clipboard. |
| `{"openUrl": url}` | Opens a URL outside the app, if its scheme is in `spellbook.urlSchemes` (`http`, `https`, `mailto`, `tel` and `sms` unless the app gives others) or is the app's own. Anything else, such as `intent:` or `file:`, is refused, and `error` says so. |

The device is at `device`, kept up to date, and every event carries it:
- `platform`, `os`, `model`, `locale` and `timezone`;
- `screen` in dp, `width`, its size class (`compact` under 600, `medium` under 840, else `expanded`), for adaptive layouts to choose with `either`, and `orientation`;
- `online`, from Android's ConnectivityManager and iOS's NWPathMonitor; desktop assumes it is;
- `notifications` and `pushToken`.

Anything that knows more about the device writes it with `spellbook.updateDevice(values)`, key by key, so writers never undo each other.

On desktop a mouse drags lists, pagers and scrolling rows and columns as a finger does, flinging as it lets go, where Compose leaves a mouse only its wheel. A wheel or trackpad turned on a pager, or a list that snaps, moves it one item each turn, the way it turned.

## Notifications

| Step | Does |
|---|---|
| `{"notifications": "request"}` | Asks for permission: Android 13's runtime permission, iOS's authorization. Writes `device.notifications` (`granted`, `denied` or `undetermined`) and emits `notification.permission`. |
| `{"notify": {"title", "body", "link", "at", "in", "id", "channel"}}` | Shows a local notification, at an ISO 8601 time, `in` seconds, or now. Tapping it opens its `link`. |
| `{"cancelNotification": id}` | Takes one back. |

Android's channels are content too, at `notifications.channels`: `[{id, name, description, importance}]`. On desktop, notifications come from the system tray, where there is one.

Remote notifications go through a `PushProvider`, set as `spellbook.push`, which registers once permission is given. Providers hand what arrives to `PushInbox`:
- the token goes to `device.pushToken` and `notification.token`;
- a message arriving in the foreground emits `notification.received`, and is shown if `notifications.foreground` is true;
- a tapped one emits `notification.opened`, and its `link` is opened, from a cold start too. On Android, a remote message tapped while the app was in the background starts it with the message's data as extras, which any app could send too, so its `link` is opened as a link from outside, without `notification.opened`.

iOS has `ApnsPush`; the app delegate forwards the token to `ConjureIos.registered`, and the gallery's shows how. Android has `FcmPush` and a messaging service in the optional `:conjure-push-fcm` module. To use it, an app adds its own `google-services.json` and applies the `com.google.gms.google-services` plugin; the gallery doesn't.

## In an app that already exists

Conjure needn't own the app. Any screen can draw a Conjure screen by its link, and the app keeps its own navigation, store, analytics, network and theme:

```kotlin
// Compose: one screen of content, its link resolved by content's own nav.links.
Conjure(spellbook, link = "product/42")

// Views: a ConjureView in any layout.
findViewById<ConjureView>(R.id.offer).apply { this.spellbook = spellbook; link = "offer/today" }
```

```swift
// UIKit, or SwiftUI through a UIViewControllerRepresentable.
let offer = ConjureViewControllerKt.ConjureViewController(spellbook: spellbook, link: "offer/today")
```

- **Guards:** a screen drawn by its link follows the link's guard, resolving it again when what the guard reads changes, so signing out of a guarded screen shows its `else` instead.
- **Navigation:** give `spellbook.hostNavigation`. Every link content opens goes to its `open` first, to push the app's own screen, a native one or another Conjure screen, or to return false and let Conjure open it. Links no pattern matches go to `unmatched`, and going back past Conjure's own screens goes to `back`.
- **The store:** `Spellbook` reads and writes through the functions it is given, so they can be the app's own store's.
- **Analytics:** `Spellbook.analytics` sends tracked events wherever the app sends its own.
- **Network:** `Network(client)` takes the app's own Ktor client, auth, logging, pinning and all.
- **Caching:** `Network(cache = HttpResponseCache(httpCacheStore()))` keeps GET responses on disk as HTTP's caching rules say: fresh ones are used without asking, stale ones are checked with `If-None-Match` or `If-Modified-Since`, and `Vary`, `no-store` and `must-revalidate` are honoured. Each request's `cache` `policy` (`default`, `no_store`, `reload`, `no_cache`, `force_cache`, `only_if_cached`) uses it as the Fetch standard has it. `staleIfError` lets an app keep working offline from what it last saw: when the server can't be reached, or answers 500, 502, 503 or 504, a stale response is used for that long, or for its own `stale-if-error`. It is bounded by `maxBytes`, the least recently used going first. On Android, `httpCacheStore(context)` needs nothing set up first.
- **The theme:** the app's `MaterialTheme` is the theme called `host`, which content can name at `themes.current` or `extend`, so content can follow the app's brand and change only what it needs to. With no themes in content at all, it is used as it is.
- **Nothing global:** each `Spellbook` is its own, so two parts of an app can draw from two stores. `SystemLinks` and `PushInbox` are only for apps that hand Conjure their deep links and notifications, and one Spellbook at a time takes what they hold: the first drawn whose navigation is ready, until it goes, when the next takes over.

## Extending

Apps add what content can't do, for content to use by name:

```kotlin
val spellbook = Spellbook(
    Reactive(source, keywords = keywords("initials" to initials)),
    stored, write,
    primitives = mapOf("map" to Primitive {
        Box(modifier.background(look.colour("raised") ?: Color.Gray)) { Text("A map of ${node["place"]}") }
    }),
    steps = mapOf("pay" to StepHandler { step, element ->
        set(route("session.receipt"), payments.pay(step["pay"] as Map<*, *>))
    }),
)
```

- **Primitives** are given the styled `node`, the `look`, the `modifier` every primitive takes, and `perform` and `emit`.
- **Steps** are given the step with its values computed, and what the action belongs to. The built-in steps are handlers too, and an app's own step of the same name replaces one.
- **Keywords** go to the Reactive, for expressions to use.

## Delivering content

Content comes from `ContentSource`s, layered by a `ContentLoader`: the bundle first, then what a server delivers over it.
- `BundledContent(files)` is a map of routes to JSON text, as the gallery's content directory is.
- `HttpContent(url, cache, fetch)` fetches a JSON map of routes and values with the app's own HTTP client. It sends the ETag, and keeps the last good delivery in a `Storage` for when the server can't be reached.

Before a delivery is applied, it is checked:
- the app is at least its `content.minimumApp`;
- every expression names a keyword the Reactive knows, with a spec its signature allows;
- every component type in the `ux.*` templates is a primitive or a template.

If a check fails, none of it is applied and `content.rejected` says why; then the source's last good delivery, such as `HttpContent`'s cache, is applied instead, so a bad push from a server leaves the content that passed before rather than the bundle. Otherwise all of it is applied in one change, and `content.applied` is emitted. `app.content` says which `version` is in use and from which `source`.

When a template fails, the component draws its `fallback`, a component, if it has one. Otherwise debug builds show what went wrong, and release builds draw nothing.

## Network

Spellbook's `http` and `socket` keywords fetch and listen from content, and its remote routes make an API part of the store: `remotes` lists patterns such as `["api", "post", "{id}"]` with a request for each, so reading `api/post/3/body/title` fetches it. `Network` gives them Ktor clients on each platform:

```kotlin
val network = Network()
Reactive(source, scope = scope, http = network.http, sockets = network.sockets, remotes = listOf("remotes"),
    events = { name, context -> scope.launch { spellbook.emit(name, context) } })
```

Requests and sockets tagged with an `action` emit events (`posts.request.succeeded`, `echo.socket.opened`...) through the same rules as everything else. A `{"send": url, "message": …}` step sends on an open socket.

## Persistence

Everything in the store lives in memory for as long as its `Spellbook` does: that is the app's state, and nothing else holds any. An app keeps one `Spellbook` for its life, in its Application or wherever it keeps such things, or one for each part of it that should stand alone.

Content lists the routes to keep past that at `persist`. A route on its own, as `"session"`, is kept on disk, between runs. `{"route": "forms", "in": "memory"}` is kept in a `MemoryStorage` the app holds, so it outlives the Spellbook, as when Android makes the activity again on a rotation or an app drawing Conjure makes its screen again, but not the app's process: half-filled forms, say, that shouldn't outlast a restart. `Persistence` restores both at start, memory over disk, saves them a moment after they change, and saves at once when the app goes to the background, where the system may end it without warning. `flush()` saves now.

Disk goes through a `Storage`, and `fileStorage(name)` keeps a file in the platform's place for an app's own files:

- Android: the app's files directory, once `useFilesOf(context)` has been called, or with `fileStorage(context, name)`, at once;
- iOS: Application Support;
- desktop: `~/.conjure`.

```kotlin
// Held by the app, not the screen, so it outlives the Spellbook.
val memory = MemoryStorage()

Persistence(spellbook, fileStorage("app.json"), memory = memory).apply {
    restore()
    keep(scope)
}
```

`encrypted()` keeps any `Storage` encrypted: what's written is sealed with a key the platform keeps, and opened as it's read, so the file on disk is never readable as it is.

```kotlin
Persistence(spellbook, fileStorage("app.json").encrypted(), memory = memory)
```

- Android: AES-256-GCM, its key in the Android Keystore, which never lets it out;
- iOS: ECIES with AES-GCM from the Security framework, its key in the Keychain, on this device only and readable once it has been unlocked after starting;
- desktop: AES-256-GCM, its key in `~/.conjure/<name>.key`, readable only by its owner, for want of a key store every desktop shares.

`platformCipher(name)` is that cipher, and any `StorageCipher` can be given instead, to keep the key somewhere else. What was kept before as plain text is read as it is and sealed there and then, unless `readPlain = false`, when it reads as nothing. What can't be opened, because its key has gone, reads as nothing and the app starts afresh: keys never leave the device, so a backup restored to another device, or the app installed again, can't open what was kept before. Leave encrypted files out of backups, or let them start afresh. What fails to open only for a while, as before an iPhone is first unlocked, is never written over, and a write that fails is tried again with the next change.

Persisting `session` brings you back to where you were. The look applies `themes.overrides` over the common and platform themes, so persisting it keeps what a user chose, such as an accent colour.

## Canvas

The `canvas` primitive draws `draw`, a list of commands, each with a `shape`:

| Shape | Values |
|---|---|
| `rect` | `x`, `y`, `width`, `height`, `corners` |
| `circle` | `x`, `y` (its centre), `radius` |
| `oval` | `x`, `y`, `width`, `height` |
| `line` | `from`, `to` |
| `points` | `points`, `closed` |
| `arc` | `x`, `y`, `width`, `height`, `start`, `sweep`, `center` |
| `path` | `d` (SVG path data), `viewBox` to scale from |
| `text` | `x`, `y`, `text`, and a text style |
| `group` | `translate`, `rotate`, `scale`, `scaleX`, `scaleY`, `pivot`, `draw` |
| `repeat` | `count`, each copy moved by `translate` and turned by `rotate` one step further, `draw` |

```json
{"type": "canvas", "width": 150, "height": 150, "draw": [
  {"shape": "circle", "radius": "48%", "fill": "raised"},
  {"shape": "repeat", "count": 12, "rotate": 30,
   "draw": [{"shape": "line", "from": ["50%", "4%"], "to": ["50%", "12%"], "stroke": {"width": 3, "color": "text", "cap": "round"}}]}
]}
```

- **Coordinates:** in dp, or as percentages of the canvas: of its width for x, its height for y, and the smaller of the two for radii.
- **Painting:** each command takes either `fill`, a colour token or a gradient, or `stroke`, with `width`, `color`, `cap` and `dash`. It also takes `alpha`.
- **Generating:** lists of commands are flattened, so content can make them with expressions, e.g. mapping data to bars or arcs.

## Images

The `image` primitive draws a picture from `url`, with [Coil](https://coil-kt.github.io/coil/), kept in memory and on disk so each is fetched once. Or from `resource`, a picture the app bundles, by the name it gives it in `LocalImageResources`.

```json
{"type": "image", "url": "https://picsum.photos/seed/7/400/600", "thumbnail": "https://picsum.photos/seed/7/16/24",
 "placeholder": "raised", "crossfade": 300, "width": 132, "aspect": 0.667, "shape": "medium", "alt": "Low Tide"}
```

| Value | Does |
|---|---|
| `fit` | `cover`, the default, `contain`, `fill`, `fitWidth`, `fitHeight` or `none`. |
| `placeholder` | A colour token or a gradient, behind the picture until it loads. |
| `thumbnail` | A small version's url, shown blurred while the full one loads. |
| `crossfade` | Milliseconds to fade the picture in once downloaded, or `true` for 200. One already on the device shows at once, so pictures don't fade in again as a list scrolls back to them. |
| `blur`, `tint` | A blur radius in dp (on Android, from Android 12), and a colour to draw it in. |
| `alt` | What it shows, for screen readers; without one, it is decoration. |
| `error` | A component drawn over it when it fails to load. |

Give an image a size, such as a `width` and an `aspect`, so its placeholder shows before the picture's size is known.

## Video and audio

`video` draws a player: ExoPlayer on Android, AVPlayer on iOS, and FFmpeg, through JavaCV, on desktop. A desktop app brings FFmpeg's native libraries for the systems it runs on, as `runtimeOnly("org.bytedeco:ffmpeg:8.1.2-1.5.14:macosx-arm64")` and `runtimeOnly("org.bytedeco:javacpp:1.5.14:macosx-arm64")`; without them a video shows its `poster` with a message, and nothing plays. Desktop draws no controls of its own, so content draws its own there. What plays is kept on the device, so each video comes over the network once: Media3's cache on Android, and on iOS a copy fetched alongside the first play. `MediaCache.maxBytes` bounds it, 200 MB unless set, the least recently played going first. `audio` plays the same way with no picture, drawing its `children` so content can put its own controls around it.

```json
{"type": "video", "id": "trailer", "url": "https://…/BigBuckBunny.mp4", "poster": "https://…/BigBuckBunny.jpg",
 "state": "media.trailer", "controls": false, "autoplay": false, "loop": false, "muted": false}
```

- **Fit and play:** `fit` is `contain`, the default, or `cover`, to fill the box and crop. `play`, true or false, plays or pauses it whenever it changes, as when only the page scrolled to should play.
- **Out of sight:** players pause with the app, unless `"background": "play"`, and play on when it comes back. A video also waits while none of it is on the screen, or a sheet or a dialog is over it, and plays on when seen again if it was playing. Drawn again where it was, as when going back to its screen or scrolling back to it in a list, a player starts where it got to.
- **Poster:** shown over the video until it first plays. A tap on it plays the video. Without a height or an `aspect`, a video is 16:9.
- **State:** if a player has a `state` route, about every half second while it changes it writes `playing`, `buffering`, `ended`, `position` and `duration` in seconds, `progress` from 0 to 1, and `elapsed` and `total` as text, such as "1:05". A player that goes while playing writes that it isn't, and emits `media.pause`.
- **Control:** actions reach a player by its `id` with a `media` step: `{"media": "play", "id": "trailer"}`. The step can also be `pause`, `toggle`, `mute`, `unmute`, or `seek` with `to`, in seconds.
- **Events:** each player emits `media.play`, `media.pause`, `media.ended`, and `media.progress` with a `quartile` (25, 50, 75 and 100, once each time through). Each event carries the player's `id`, `url`, `position` and `duration`.

## Motion and gestures

Anything on screen can move, as data. A component hands these to the outermost primitive its template draws.

| Value | Does |
|---|---|
| `animate` | Its values move to new ones instead of jumping: `alpha`, `scale`, `rotate`, `translate` {x, y}, `width`, `height`, `background`, `corners` and `shadow`. A token in the theme's `motion` (`quick`, `gentle`, `bouncy`, `snappy`...), a duration, or `{duration, delay, easing, spring: {damping, stiffness}}`. Easings are names, the theme's `easings`, or a cubic bezier `[x1, y1, x2, y2]`. |
| `pressed`, `hovered`, `focused`, `selected`, `disabled` | Values over its own while that holds, e.g. `{"pressed": {"scale": 0.95}}`, moving there and back; one it has no value of its own for moves from where it would rest (scale and alpha 1, the rest 0, its own size, no background). Each may have an `if`. Themes' `components` can give them too. |
| `enter`, `exit` | How it arrives and goes: `"fade+slideUp"`, `"pop"`, `"rise"`, or `{fade, slide, distance, scale, expand, stagger, ...}`. A child of a box, column or row needs an `id` or `key` for its exit to play; `"exit": false` goes at once, and one that comes back while going returns from there. |
| `swap` | Animates from what it drew to what it draws now: `fade`, `slide`, `scale`, `flip` or `none`. |
| `loop` | `{property, from, to, duration, reverse}`, or a list: pulses, spinners and shimmers. |
| `timeline` | `[{at, values, duration, easing}]`, played when drawn and whenever `trigger` changes, `repeat`ed if asked. |
| `parallax`, `onScroll` | Follow the nearest scrolling container as each frame is drawn: `{property, from: {offset, value}, to: {offset, value}}`. |
| `shared` | A key: the same key on the next screen moves it there as the navigator changes screens. |
| `onLongPress`, `onDoubleTap` | Actions. |
| `swipe` | `{onSwipeLeft, onSwipeRight, onSwipeUp, onSwipeDown, threshold, tilt, away}`. |
| `draggable` | `{axis, snap: [points], route, onRelease}`: it settles on the nearest snap point and writes `{x, y, index}` at `route`. |

- **Text:** `count: true` moves through the numbers to a new one; `roll: true` rolls its digits.
- **Lists:** `animateItems`, `scrollState` (a route for `{index, offset, atTop, atEnd, direction}`), `snap` (settling with an element at the start), `pages` (true, or a page length, to draw it as a pager, moving a page a swipe; its `scrollState` adds `settled`, the page it came to rest on), `startAt` (the index to show first), a `scroll` step for a list with an `id` (`{"scroll": "feed", "to": 3}`, or `"end"`), `sticky` on elements, `onEndReached` with `endThreshold`, `onRefresh` with `refreshing`, and `dismissible: {onDismiss, background}`.
- **Lazy all the way down:** a component in a vertical list marked `inline` gives up its children to the list, so each is drawn only when on screen rather than with the rest. They are still drawn as though inside it, with its `theme`, matching selectors such as `"section text"` and carrying it in their events' lineage. `inline` is true, or `{padding, spacing}` for what it gave its children; themes can mark components inline by selector, as `"section": {"inline": {"padding": {"horizontal": "gutter"}, "spacing": "m"}}`, so every screen's sections are lazy without content saying so. Rows, grids, and lists drawing data with `each` or tapped with `onItemTap`, don't inline.
- **Recycling:** elements of the same kind share compositions as they scroll by: a component's own type, before its template draws it, or its `recycle` when elements of one type draw very differently.
- **Actions:** `{"haptic": "light"}` ("medium", "heavy", "selection", "success" or "warning") and `{"wait": 800}`.
- **Sheets:** they follow a drag down, and go back when let go far or fast enough.
- **Animations:** the `animation` primitive plays Lottie JSON from content, with `play`, `loop`, `speed`, `progress` or `scrollProgress`. Canvas commands take `animate`, with `from` for their first values, and paths, points and lines take `trim`.
- **Reduced motion:** when `device.reducedMotion` or the theme's `motion.reduced` is true, values move at once, entrances and swaps only fade, and loops and timelines stop.

## Payments

Google Pay on Android and Apple Pay on iOS are a step and a primitive. A `pay` step asks for a payment; every value is computed like any step's, with what was tapped as `item`:

```json
{"pay": {"id": "order-123",
         "total": {"amount": 42.5, "currency": "GBP", "label": "Shop"},
         "items": [{"label": "Tea", "amount": 40, "type": "final"}, {"label": "Tax", "amount": 2.5, "type": "pending"}],
         "country": "GB",
         "merchant": {"name": "Shop", "id": "merchant.com.example"},
         "networks": ["visa", "mastercard", "amex"],
         "shipping": {"required": true, "options": [{"id": "standard", "label": "Standard", "amount": 0, "detail": "3-5 days"}]},
         "contact": {"email": true, "phone": false, "name": true},
         "gateway": {"name": "stripe", "merchant": "…", "parameters": {"stripe:version": "…", "stripe:publishableKey": "…"}},
         "onSuccess": {"set": "order.paid", "to": {"{returns}": {"item": ["token"]}}},
         "onCancel": {"set": "order.status", "to": "cancelled"},
         "onFailure": {"set": "order.error", "to": {"{returns}": {"item": ["error"]}}}}}
```

- **Results:** the three actions aren't computed with the step: one of them is performed when the payment ends, with what happened as `item`.
  - `onSuccess` gets `{id, method, token, network, amount, currency, contact, shipping}`. From Google Pay, `token` is its token, a JSON string. From Apple Pay, it is `{paymentData, transactionIdentifier, paymentMethod}`. `contact` has the `email`, `phone`, `name` and billing `address` asked for. `shipping` has the `address` and the chosen `option`. Addresses are `{name, lines, city, region, postalCode, country, phone}` on both platforms.
  - `onCancel` gets `{id}`.
  - `onFailure` gets `{id, error}`.
- **State:** the step writes `payments.<id>`: `{status, error}`, the status `pending`, `authorised`, `cancelled` or `failed`.
- **Once:** a payment runs in the Spellbook's `scope`, so it outlives the screen that asked for it and an activity made again on a rotation. While one is under way, another `pay` with its id, from a second tap, say, is ignored: it writes, emits and performs nothing. The device shows one sheet at a time, so a `pay` for another id while a sheet is open fails, saying so.
- **Events:** each payment emits `payment.started`, then `payment.authorised`, `payment.cancelled` or `payment.failed`. They carry `id`, `amount`, `currency` and `method`, and `error` when one fails. They never carry the token.
- **Available:** `payments.available` is written at start, `{googlePay, applePay}`, from Google Pay's `isReadyToPay` and Apple Pay's `canMakePayments(usingNetworks:)`, so content can show the right button, or none.
- **Shipping:** with `options`, `total` is the cost before shipping, and the chosen option is added to it. On iOS the total follows the person's choice in the sheet. On Android it uses the first option: Google Pay's sheet can only offer a choice through a callback service. `items` are listed above the total; a `pending` item, or a total with `"type": "pending"`, is an amount that may still change.
- **Merchant:** `merchant.id` is the Apple Pay merchant id. Without it, iOS uses `ApplePayMerchantIdentifier` from the app's Info.plist. Google Pay's merchant id is the app's, given to `installPayments`.
- **Gateway:** `gateway` tells Google Pay who will charge the token (`gateway` and `gatewayMerchantId`, plus any `parameters`), or `"name": "direct"` to encrypt it with your own key. Without one, it uses Google's `example` gateway, which works in TEST. Apple Pay ignores it: its token works with any gateway.

### Charging

The device only authorises a payment; nothing is charged until your server sends the token to your gateway. Conjure has no server part. `onSuccess` usually posts the token, either with Spellbook's `http` keyword in a `set` step or with a custom step:

```json
"onSuccess": {"set": "order.receipt", "to": {"{returns}": {"http": {"request": {
  "url": "https://api.example.com/charge", "method": "POST",
  "body": {"{returns}": {"object": {"order": {"{returns}": {"item": ["id"]}}, "token": {"{returns}": {"item": ["token"]}}}}}}}}}}
```

On iOS, Apple Pay's sheet keeps spinning until `onSuccess` has been performed, so this request is part of paying. If the action throws, the sheet shows a failure. Google Pay's sheet has already closed by then.

### The button

`payButton` draws the platform's own button: Google Pay's from `com.google.pay.button:compose-pay-button` on Android, and a `PKPaymentButton` on iOS. On desktop it draws a plain button.

```json
{"type": "payButton", "kind": "buy", "style": "dark", "corners": 12, "onTap": {"pay": {…}}}
```

| Value | Does |
|---|---|
| `onTap` | What a tap does, normally a `pay` step. |
| `kind` | `buy` (the default), `checkout`, `pay`, `plain`, `book`, `donate`, `order` or `subscribe`. It isn't called `type`, because `type` names the primitive. |
| `style` | `dark` (the default), `light`, `outline` or `automatic`, to follow dark mode. |
| `corners`, `networks`, `enabled` | Its corner radius, the card networks Google Pay's button shows, and false to ignore taps. |
| `text` | The words on the plain button. |

Without a height it is 48 high, and without a width it fills the width it has.

### Wiring it up

- **Android:**
  - Call `installPayments(this)` in `onCreate`, before `setContent`. It makes the PaymentsClient and registers the Activity Result launcher for Google Pay's sheet.
  - It runs in `WalletConstants.ENVIRONMENT_TEST`, which needs no merchant account and charges nothing. For production, pass `environment = WalletConstants.ENVIRONMENT_PRODUCTION, merchantId = "…"` once Google has approved the app.
  - Add `<meta-data android:name="com.google.android.gms.wallet.api.enabled" android:value="true" />` to the manifest's `application`.
- **iOS:**
  - Nothing to call: `ApplePay` uses a PKPaymentAuthorizationController, which needs no view controller.
  - The app needs the In-App Payments entitlement, `com.apple.developer.in-app-payments`, listing its merchant ids, and `ApplePayMerchantIdentifier` in Info.plist (or `merchant.id` in content).
  - The gallery has the placeholder `merchant.conjure.gallery`. The simulator shows the sheet with test cards. A device needs a merchant id registered to your team in an Apple developer account.
- **Desktop:** there are no payments. `payments.available` is all false, and a `pay` step does `onFailure` with "Payments aren't available on desktop".
- **Demos and tests:** `spellbook.payments = FakePayments()` authorises every payment with a fake token. It can be told what to return, and it keeps the requests it was given. The desktop gallery uses it when run with `-Dconjure.payments=fake`.
- **Your own:** implement `Payments` and give it to `spellbook.payments` to pay some other way.

## Primitives

| Type | Draws | Its own values |
|---|---|---|
| `box` | `children` on top of each other | `contentAlign` |
| `column`, `row` | `children` in a line | `spacing`, `arrange`, `align`, `scroll` |
| `list` | `items`, lazily: a LazyColumn, LazyRow or lazy grid | `direction`, `each`, `onItemTap`, `onItemAppear`, `columns` or `minWidth`, `itemWidth`, `itemHeight`, `itemAspect`, `spacing`, `contentPadding`, `context`; elements `inline` and `recycle` |
| `text` | `text`, or a list of parts joined, `{"percent": 0.5}` among them | `style`, and any value of a text style |
| `spacer` | space | `size`, or `weight` |
| `progress` | a bar | `value`, `color`, `track` |
| `field` | a text input, bound to a route | `bind`, `label`, `placeholder`, `helper`, `error`, `keyboard`, `imeAction`, `onSubmit`, `secure`, `lines`, `maxLength`, `autofill`, `leading`, `trailing`, `box`; see [Forms](#forms-and-inputs) |
| `toggle`, `checkbox` | a switch, a checkbox | `bind`, `label` |
| `radio`, `segmented`, `picker` | one of `options` | `bind`, `label`, `options` |
| `slider`, `stepper` | a number | `bind`, `min`, `max`, `step` |
| `datePicker`, `timePicker` | a date or time in a dialog, kept as ISO text | `bind`, `min`, `max` |
| `form` | `fields`, keeping their values and checking them | `id`, `rules`, `onSubmit`, `values` |
| `crossfade` | `child`, fading when `key` changes | |
| `navigator` | the screen showing, sheets and dialogs, with transitions | |
| `canvas` | drawing commands | `draw` |
| `image` | a picture from `url`, or a bundled `resource` | `fit`, `placeholder`, `thumbnail`, `crossfade`, `blur`, `tint`, `alt`, `error` |
| `video` | a player | `url`, `id`, `autoplay`, `loop`, `muted`, `controls`, `poster`, `state` |
| `audio` | its `children`, playing with no picture | `url`, `id`, `autoplay`, `loop`, `muted`, `state` |
| `payButton` | Google Pay's or Apple Pay's own button, or a plain one on desktop | `onTap`, `kind`, `style`, `corners`, `networks`, `enabled`, `text`; see [Payments](#payments) |

| `animation` | a Lottie animation | `source`, `play`, `loop`, `speed`, `progress`, `scrollProgress` |

All of them take:
- `width`, `height`, `fill`, `aspect`, `weight` and `align`;
- `margin` and `padding`;
- `background` or `gradient`, `shape` (or just `corners`), `border`, `shadow` and `alpha`;
- `insets`, `onTap`, `onAppear` and `inspect`.
- `label` and `a11y`, for screen readers: `{"label", "hint", "role", "heading", "hidden", "live", "selected", "stateDescription"}`; see [Accessibility](#accessibility).

- `insets`, `onTap`, `onAppear` and `inspect`;
- `scale`, `rotate`, `translate` and `pivot`, and everything in [Motion and gestures](#motion-and-gestures).

## Tokens

```json
{
  "colors": {"accent": "#7C9CFF", "accentSoft": "accent/18", "text": "#F2F4F8"},
  "spacing": {"s": 8, "m": 12, "gutter": 20},
  "shapes": {"pill": {"type": "pill"}, "ticket": {"type": "cut", "corners": 10},
             "leaf": {"type": "rounded", "corners": {"topStart": 28, "bottomEnd": 28}}},
  "typography": {"body": {"size": 15, "lineHeight": 22},
                 "caption": {"base": "body", "size": 12, "weight": 500, "color": "muted"},
                 "code": {"size": 13, "family": "mono", "color": "teal"}}
}
```

| Token kind | What it holds |
|---|---|
| Colours | Hex values, or the names of other colours. `"accent/40"` is accent at 40% opacity. |
| Spacing | Sizes in dp, for padding, margins, spacing, widths and heights. |
| Shapes | `rounded` or `cut`, with corners as one number or one per corner; or `circle`, `pill` or `rectangle`. |
| Typography | Each style has `size`, `weight` (100 to 900, or a name), `lineHeight`, `spacing` (letter spacing, in em), `family` (sans, serif, mono or cursive), `italic`, `decoration`, `uppercase` and `color`. A style can name a `base` style and take its values for any it doesn't give. Text without a style uses `body`. |

## The gallery

[`gallery/`](gallery) is an app made only of content, in [`gallery/content`](gallery/content). It shows:
- the type scale, families, weights and treatments;
- buttons in every variant, size and shape, with icons and disabled, plus chips, badges and avatars;
- shapes, elevation, borders and gradients;
- the palette and its opacities;
- navigation: every transition, sheets, dialogs, deep links and the stack;
- canvas: shapes, a chart and a donut from data, a clock and a flower from `repeat`, and SVG paths;
- media: posters in a lazy row with blur-up, every fit and treatment, and a video and an audio driven by actions, showing their progress from the store;
- persistence: an accent colour that survives a restart, along with where you were;
- events: the live log of everything tracked, newest first;
- network: a request, a remote route and an echoing WebSocket;
- forms: a sign-up form checked by rules in content, inputs bound anywhere, focus steps, and what the device says;
- the platform: share, copy, open a URL, links from outside, guards, notifications, and live readouts of `device`, `app.state` and the content in use;
- motion: values that spring, interaction states, entrances and exits, swaps, loops, a timeline, gestures, Lottie, a
  shared element to a detail screen, a collapsing header, swipe to remove, pull to refresh and paging;
- payments: what the device can pay with, a pay button for a £12.99 order, and how it ended;
- a shop, end to end: products from an API by remote routes, a product page by its link, a basket counted with `add` and kept across restarts, totals and delivery worked out with `math` and written with `text`, a checkout form checked by rules, Google Pay or Apple Pay for the total, and the order, every step tracked. `conjure://product/12` opens a product from outside.

A screen's name mustn't be a primitive's: a screen called `canvas` would be drawn as an empty canvas.

Each platform has its own look:
- desktop puts the tabs in a sidebar;
- iOS has its own tab bar and button, and its own type sizes and accent colour in `themes.ios`.

Run it:
- Desktop: `./gradlew :gallery:desktopApp:run`, with `--args=conjure://colour/pink` to start at a link.
- Android: `./gradlew :gallery:androidApp:installDebug`.
- iOS: run `xcodegen generate` in `gallery/iosApp`, then open `ConjureGallery.xcodeproj` and run it.

Debug builds add three things:
- A long press shows a component, its template and what that computes to, and lets you edit the template live.
- An overlay shows frame rate and compute timings.
- On Android, content can be pushed while the app runs:

  ```sh
  adb push theme.json /sdcard/Android/data/conjure.gallery/files/theme.json
  adb shell am broadcast -a conjure.gallery.PUSH --es file theme.json
  ```

  The file holds routes and values, e.g. `{"themes.common.colors.accent": "#F472B6"}`. It's checked as delivered content is, so a push that names an unknown component or keyword is rejected whole.

## Building

Clone it and build: Spellbook, and AnySubscripts for the gallery, come from their releases on GitHub Packages, at the versions in `gradle.properties`. GitHub Packages asks for a token even to read a public package, so the build uses yours, from the first of:
- `GITHUB_TOKEN` in the environment, as in CI;
- `gpr.user` and `gpr.key` in your own `~/.gradle/gradle.properties`;
- the GitHub CLI's login, given the scope once: `gh auth refresh -s read:packages`.

No token is ever kept in this repository. To work on Spellbook and Conjure together, check Spellbook out beside this one, at `../Spellbook`: it is built along with Conjure in place of the release.

Each push to main whose tests pass is released as the next semantic version its conventional commits call for, on GitHub and GitHub Packages as `io.github.ghosalmartin:conjure`.
