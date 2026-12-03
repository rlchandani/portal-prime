# Portal-to-Portal photo sync — design and rollout (2026-12-02)

## Problem
Photos uploaded from the phone to one Portal (default `/sdcard/Pictures/Immortal`) stay on that
Portal. Other Portals never see them unless the phone sends each one there too.

## Goal (owner request)
- Portals on the home network keep a shared photo album in sync among themselves, no phone needed.
- A Settings switch turns sync on. A second switch chooses whether deletions sync too
  (default: additions only).
- Production quality: secure, bounded, recoverable, tested, staged rollout.

## Decisions (defaults chosen; owner can change any)
| Topic | Decision | Why |
|---|---|---|
| What syncs | The shared album folder `/sdcard/Pictures/Immortal` (the phone app's default upload folder) on every Portal | One well-known place; uploads already land there |
| Settings | `photoframe.photoSync` and `photoframe.photoSyncDeletes`, HOUSEHOLD scope ("Synced across your Portals"), both default OFF | Turning it on once turns it on everywhere; reuses SettingsSync (Lamport last-writer-wins) |
| Identity | A photo = SHA-256 of its bytes | Same photo under two names isn't copied twice; integrity check for free |
| Direction | Pull: each Portal fetches what it lacks from a peer | A Portal only ever writes its own disk, by its own decision |
| Deletes | A local delete records a tombstone (hash, by, when; kept 30 days). A peer applies it only when "sync deletes" is ON; the deleting Portal never re-downloads it either way | Deletes are opt-in; no ping-pong |
| Safety on delete | Synced deletions move the file to `.photosync-trash/` (kept 30 days), never `rm` | A mistaken or malicious delete is recoverable |
| Name clash | Same name, different photo: save as `name (2).jpg` | Never overwrite |
| Trust | Household key: HouseholdBus signed signal; `PeerRequestGate` header auth; HouseholdSeal for the index; chunked AES-GCM for bytes (CallMessageCrypto pattern); LAN-only | All existing, audited pieces |
| Limits | 20 MiB per photo (same as upload), one fetch at a time per Portal, 120 s per photo, free space ≥ size + 512 MiB, index ≤ 5000 photos | Bounded memory, threads and disk |
| Freshness | Rescan the folder every 60 s and right after a phone upload/delete; signal on change | Matches the settings-sync cadence |
| Showing them | New photos appear at the next screensaver start (as phone uploads do today) | No new frame plumbing in v1 |

## Protocol
1. Each Portal keeps a local index of the shared folder: `{hash, name, size, mtime}` + tombstones.
   Hashes are cached by `path:size:mtime` so only new files are hashed.
2. Every 60 s and on change it broadcasts `photos_rev {d=digest, h=host, p=port, n=count}` on the
   HouseholdBus (signed, replay-guarded).
3. A Portal seeing a different digest POSTs its sealed index to the peer's `/remote/photopeer`
   and receives the peer's sealed index back.
4. For each hash it lacks (and hasn't tombstoned), it POSTs `/remote/photofetch {hash}` and receives
   the photo sealed in 64 KiB AES-GCM chunks. It verifies size and SHA-256, then stores it through
   the upload policy (temp file, magic bytes, bounds decode, atomic rename).
5. Tombstones received with "sync deletes" ON move matching local files to the trash.

## Plan
1. POC: index + digest signal + index exchange + sealed fetch between Family Area and Living Area,
   driven by a fleet debug action. Proof: a photo copied to one shows up byte-identical on the other.
2. Production: settings rows, delete tombstones and trash, name clashes, limits, upload/delete hooks,
   status line in Settings ("Synced 23 photos with 1 Portal · just now"), unit tests for the index,
   diff, tombstones, sealing and routes.
3. Rollout: install on Family Area and Living Area → enable on one → verify both ways, deletes off
   and on, a clash, a large file → OTA once the owner says go.

## Known limits (v1)
- Only the shared album folder syncs (not `/sdcard/Pictures/PortalInstaller` from the old Toolkit app).
- A Portal whose Photo Frame isn't set to a local folder won't show synced photos until it is.
- Peer routes exist while the Fleet agent or phone remote is on (true on household Portals).

## POC results (2026-12-02, Family Area + Living Area, both 1.343)
- Enabling on one Portal turned it on for both (household setting) within 15 s.
- First run merged the albums both ways (8 + 11 → 19 each); verified byte-identical by SHA-256 over raw downloads.
- Found + fixed: an exchange answered before the first scan made Living fetch 8 photos it already held
  (saved as "name (2)"). Fix: rescan before deciding, decline exchanges until scanned, and move exact
  clash-copy duplicates to the trash (cleaned the 8 automatically).
- Add on Living → on Family in 21 s, identical. Delete with sharing off → stays local, never re-fetched.
  Delete with sharing on → removed from the other Portal into its trash in 10–35 s. Re-added photo kept.
- Left on: Share photos ON, Also share deletions OFF.
