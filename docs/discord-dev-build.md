# AshVehicles — Dev Build
Military aircraft and ground vehicles for Minecraft: jets, helicopters, tanks, missiles, radar, team deathmatch and combat AI.

⚠️ **This is an unfinished development build.** Expect bugs, crashes and balance changes. **Back up your world first** (better: use a new test world).

## Requirements
Pick **one** column. The same AshVehicles jar works on both.

**NeoForge (recommended)**
- Minecraft **1.21.1**
- NeoForge **21.1.250** or newer
- Java **21**
- GeckoLib (NeoForge) **4.9.2** or newer — required

**Forge (experimental port)**
- Minecraft **1.20.1**
- Forge **47** or newer
- Java **17**
- GeckoLib (Forge) **4.8** or newer — required

Optional: JEI, Distant Horizons

## Install
1. Install NeoForge or Forge.
2. Put the AshVehicles jar and the matching GeckoLib into your `mods` folder.
3. Start the game.

Multiplayer: the server **and** every client need the same jar.
Updating: delete the old AshVehicles jar first. Never keep two.

---

## Getting started
- Get machines from the **AshVehicles** creative tab, or craft them at the **Vehicle Workbench**.
- Use the vehicle item on the ground to place it, then **right-click** the machine to board.
- **Fuel Can**: right-click a vehicle to refuel.
- **Ammunition**: right-click a parked vehicle to load it.
- **Wrench**: remove weapons/pods, pack a vehicle away, or clear a wreck.
- All keys can be changed in Options → Controls → AshVehicles.

## Controls — common
- **Left click** — fire
- **Mouse wheel** — cycle weapons
- **Right click (hold)** — aim / gunner sight / targeting pod view
- **Middle mouse (hold)** — free look
- **Left Alt** — leave vehicle (not Shift!)
- **K** — switch seat
- **U** — extinguish fire / repair (stop on the ground to repair)
- **X** — spot enemy
- **N** — thermal white-hot / black-hot

## Controls — ground vehicles
- **W / S / A / D** — drive and steer
- **Space** — brake
- **Z** — machine gun

---

## Controls — aircraft
- **S / W** — pitch up / down
- **A / D** — roll
- **Q / E** — yaw (also steers on the ground)
- **Left Shift / Left Ctrl** — throttle up / down (helicopters: climb / descend)
- **M** — mouse aim on/off
- **Space** — hover hold (helicopters) / designate (pod view)
- **G** — landing gear
- **F** — flaps
- **B** — air brake
- **R** — VTOL nozzle
- **Y** — flight limit
- **O** — weapon bay
- **H** — rear ramp
- **J** — jettison drop tanks
- **C / V** — release / cycle countermeasures (flare, chaff)
- **I** — radar mode (Off / RWS / TWS)
- **L** — lock / unlock target

Tip: when looking at the cockpit panel, left click presses the button instead of firing.

---

## Team Deathmatch (operator permission required)
1. `/tdm team add red red "Red Team"` (repeat for a second team)
2. Place a Team Spawn block, look at it: `/tdm spawn red`
3. Place Capture Points, stand on one: `/tdm point add A 30`
4. `/tdm join red <player>`
5. Optional AI: `/tdm bot red 4`
6. `/tdm start`

Players touch their team's spawn pad to choose a machine and loadout.

## Known issues / notes
- **Forge 1.20.1**: rendering, keys and shooting are tested in a dev environment only. Mouse input, GUIs, sound, missiles/bombs and multiplayer are **untested**.
- Ships are unfinished and hidden.
- Fast aircraft load chunks quickly. It is heavy on servers and on world generation — pre-generated terrain helps.
- Shader and optimization mods are not fully tested. If something renders wrong, retry with only AshVehicles + GeckoLib.

## Reporting bugs
Please include:
- Minecraft + loader version (NeoForge or Forge)
- Single player or server
- Mod list
- Steps to reproduce (vehicle / weapon names help)
- `logs/latest.log` (and the file in `crash-reports/` if it crashed)
- Screenshot or video if possible

## Rules
All Rights Reserved. Please **do not re-upload or redistribute** the jar. Share the link to this channel instead.
