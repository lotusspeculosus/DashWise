# The Suzuki engine data block (21 00)

Standard OBD (mode 01) doesn't give the engine oil temperature on many cars – the 2020 Swift Sport
(K14C) reports PID 5C as unsupported, and its engine refuses every mode 22 request. Car apps that
still show oil temperature get it from a **manufacturer request**.

## How it was found

1. Publicly shared Suzuki sensor-definition files describe their values as **service 21** requests:
   oil temperature, intake air, MAF, battery current and temperature and pedal position all come from
   `21 00` on the engine (7E0), each at its own byte position.
2. A live test sent `21 00` to the engine: it answers with `61 00` and about **208 data bytes**.
3. Coolant and intake air in that block match the standard OBD values **exactly**, confirming how the
   positions and formulas are read.
4. A 17-minute drive (cold start, motorway, hard accelerations, coasting) confirmed **byte 8** as oil
   temperature by its behaviour: equal to coolant at start, up to 17 °C behind it while warming up,
   still rising after the thermostat opened, settling 5–9 °C above coolant at motorway speed, never
   jumping more than 1 °C per 2 seconds.

The engine **calculates** this oil temperature (a model); it is the value the engine itself uses.

## What is known

Byte numbers are data positions after `61 00`.

| Byte | Value | Formula | Status |
|---|---|---|---|
| 8 | Engine oil temperature (calculated) | `A − 40` °C | **confirmed** (definition + behaviour) |
| 42 | Coolant temperature | `A − 40` °C | **confirmed** (matches mode 01 exactly) |
| 43 | Intake air temperature | `A − 40` °C | **confirmed** (matches mode 01 exactly) |
| 38–39 | Mass air flow | `(A·256 + B) / 100` g/s | likely |
| 17 | Short-term fuel trim | `(A − 128) / 128 × 100` % | likely |
| 21 | Long-term / total fuel trim | `(A − 128) / 128 × 100` % | likely |
| 111 | Battery temperature | `A − 40` °C | from the definitions, constant so far |
| 40 | Vehicle speed? | `A` km/h | lead (follows speed perfectly) |
| 35 | Engine speed related | ? | lead |
| 23, 41 | Air-flow related | ? | lead |
| 48 | Fuel related – drops to 0 on overrun fuel cut | ? | lead |

No lambda / air-fuel ratio value was found: no byte gets richer under full load.

## How DashWise uses it

- **Oil temp** is a normal gauge ("calculated by the engine"), on Live, Android Auto, in trips
  (max oil, warning above 130 °C) and in the warm-up guide.
- The block is read **once every 2 seconds** and shared by every value from it.
- Every trip log stores the raw block in the column `engine_block_2100`.
- The **Decode tool** offers the whole block: watch the bytes that change, record them, get per-byte
  suggestions, confirm a byte as a new gauge (it reads from the same block – no extra request).

Only `21 00` to the engine is allowed; see [SAFETY.md](SAFETY.md).
