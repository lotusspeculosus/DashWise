# Safety: what DashWise may send to the car

DashWise only **reads**. Every command goes through one gate, `safety/CommandGuard.kt`, which is checked
twice: in the command queue (`ElmLink.send`) and again right before the Bluetooth write
(`BleTransport.writeCommand`). A rejected command is never sent and shows up as `BLOCKED …` in the
adapter traffic log.

## Allowed

| Request | What it is | Shape |
|---|---|---|
| `01 xx` | Current data (standard PIDs) | 1–6 PIDs |
| `03` | Stored trouble codes | no data |
| `09 xx` | Vehicle info (e.g. VIN) | one byte |
| `22 xxxx` | ReadDataByIdentifier (manufacturer DIDs) | exactly one 16-bit DID |
| `21 00` | **Only this one** manufacturer request: the Suzuki engine data block (read-only) | exactly `2100` |

`21 00` is sent only to the engine control unit (7E0), never to the broadcast address, at most every
2 seconds. If an engine doesn't answer it (other makes), the app stops asking for the rest of the
connection. Every other `21 xx` is rejected.

### Automatic requests

- **Compatibility report** (first connection to a new car): `ATI`, `ATDPN`, the broadcast `01 00`,
  `01 00 … 01 C0` and `09 02` – nothing else.
- **Help add your car** (deep scan): only `22 xxxx`, only to `7E0`–`7E7` and only to control units
  that answered `01 00` (engine and gearbox – airbag, ABS and body units don't). It pauses by itself
  while the car moves (checked with `01 0D`) or the battery is below 12 V (`ATRV`), never asks the
  VIN / serial-number DIDs, and stops asking a control unit that refuses service 22 altogether.
- `21 00` and the other Suzuki-only features run only when the VIN says Suzuki (or there is no VIN).

## Blocked

Everything else, including `04` (clear codes), `10` (diagnostic session control), `11` (reset), `14`,
`19`, `27` (security access), `2E` (write data), `2F` (actuator control), `31` (routines), `34`–`37`
(transfers), `3E`, `85`, and any other `21 xx`.

## Adapter commands

- Only a fixed list of AT commands: `ATZ ATE0 ATL0 ATS0 ATH1 ATSP6 ATRV ATI AT@1 ATDP ATDPN ATST xx ATAT0`.
- `ATAT0` (adaptive timing off) only changes how long the adapter itself waits for an answer; nothing
  goes on the bus. DashWise uses it only when the car answers the direct request but the broadcast
  `0100` gets `NO DATA` – some (clone) adapters give up before a slow engine answers. Then it tries
  once more with `ATAT0` + `ATST FF` and, if the engine answers, keeps a wait just long enough for it.
  `ATAT1`/`ATAT2` stay blocked.
- `ATSH` only with a diagnostic request ID (`7DF`, `7E0`–`7E7`). Otherwise a harmless payload could be
  put on an arbitrary CAN ID where some module would read it as a control frame.
- Raw-CAN and monitor modes (`ATCAF0`, `ATMA`, `ATCM`, `ATBD`, `ATPP` …) are not on the list.
- Internal names used inside the app (such as the Decode tool's `21@7E0` for the engine block) can
  never become a CAN ID: the guard rejects them.

## Prepared but switched off

The code can read **freeze frames** (mode `02`) and can **search the car's protocol automatically**
(`ATSP0` and friends, for K-line / J1850 / 29-bit cars). Both are switched off: they only run when the
guard allows those commands, and it doesn't. Turning them on means changing `CommandGuard` on purpose
(and its tests). Nothing in the app can do that at runtime.

## Tests

`CommandGuardTest` checks the allowed shapes, every blocked service, malformed input, adapter commands
outside the list, that `ATAT0` is the only adaptive-timing command allowed, the single allowed `21 00`, and that the internal engine-block name is rejected.
`DeepScanTest` checks that every deep-scan request passes the guard, that write / reset / session /
security requests can't, which control units are scanned, and that VIN-like replies are dropped.
