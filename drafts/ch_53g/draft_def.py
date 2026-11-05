"""The CH-53G's definition before the vehicle editor adds the hit boxes and the chase camera (build_def.js).
Numbers are in the machine's own axes (blocks; +x right, +z forward), from the model at scale 0.94:
block = model unit * 0.05875, z = -(model z).

    python draft_def.py draft.json
"""
import json, sys

U = 0.94 / 16


def mp(x, y, z):
    return [round(x * U, 3), round(y * U, 3), round(-z * U, 3)]


EYE = [(9.5, 41.0, -75.0), (-9.5, 41.0, -75.0)]          # cockpit_ch53.EYES
SEAT_FROM_EYE = (0.0, -1.446, -0.10)                      # the F-22's seat point against its eye
GUN = {-1: (-15.6, 34.0, -51.8), 1: (15.6, 34.0, -51.8)}  # build_ch53: the door guns' pivots


def pilot(e):
    eye = mp(*e)
    return {'pos': [eye[0], round(eye[1] + SEAT_FROM_EYE[1], 3), round(eye[2] + SEAT_FROM_EYE[2], 3)], 'eye': eye}


def main(out):
    seats = [pilot(EYE[0]), pilot(EYE[1])]
    for s in (-1, 1):
        g = mp(*GUN[s])
        seats.append({'pos': [round(s * 0.62, 3), 0.75, g[2]], 'eye': [round(g[0] - s * 0.05, 3), round(g[1] + 0.12, 3), g[2]]})
    for z in (1.9, 0.9, -0.1, -1.1, -2.1):
        for s in (-1, 1):
            seats.append({'pos': [round(s * 0.8, 3), 0.75, z], 'eye': [round(s * 0.8, 3), 1.97, z]})
    hp = []
    for s, name in ((-1, 'left_door'), (1, 'right_door')):
        g = mp(*GUN[s])
        hp.append({'name': name, 'pos': [round(s * 1.35, 3), round(g[1] + 0.05, 3), g[2]], 'fixed': 'ashvehicles:mg3',
                   'ammunition': ['ashvehicles:machine_gun_ap', 'ashvehicles:machine_gun_ball']})
    d = {
        'type': 'helicopter',
        'hitbox': {'width': 5.0, 'height': 4.5, 'tracking_range': 12, 'boxes': []},
        'model': {'scale': 0.94,
                  'bones': {'rotor': 'rotor', 'tail_rotor': 'tail_rotor', 'nose_gear': 'gear_nose',
                            'left_gear': 'gear_left', 'right_gear': 'gear_right', 'ramp': 'ramp'},
                  'ramp_travel': 30},
        'engine': {'max_thrust': 0, 'throttle_rate': 0.018, 'spool_rate': 0.22, 'sea_level_density': 1,
                   'fuel': {'capacity': 2400, 'burn_rate': 0.07, 'idle_fraction': 0.25, 'refuel_rate': 200}},
        'wing': {'max_speed': 2.15, 'stall_speed': 0.375, 'lift': 0, 'lift_slope': 5.5, 'stall_angle': 15,
                 'drag': 0.0026, 'induced_drag': 0, 'lateral_drag': 0.14, 'ground_effect': 0.25, 'span': 22},
        'handling': {'pitch_rate': 0.9, 'roll_rate': 3.3, 'yaw_rate': 2.2, 'control_lag': 0.3, 'weathervane': 2,
                     'alpha_limit': 1, 'aero_damping': 0.05},
        'airframe': {'nation': 'de', 'cost': 300, 'mass': 19050, 'payload': 5400, 'health': 340, 'crash_speed': 0.3,
                     'explosion_power': 4, 'max_g': 3, 'hold': {'anchor': [0.0, 2.0, -0.2], 'size': [2.1, 2.0, 6.6]},
                     'seats': seats},
        'rotor': {'lift': 0.03, 'spool_ticks': 110, 'translational_lift': 0.15, 'translational_speed': 0.2,
                  'authority': 0.8, 'max_tilt': 18, 'trim': 0.5, 'stability': 0.2, 'hover_drag': 0.025,
                  'disc_drag': 0.027, 'bluff_drag': 12, 'torque': 0.15, 'rpm': 185, 'tail_rpm': 699},
        'landing_gear': {'cycle_ticks': 60, 'drag_penalty': 0.3, 'rolling_friction': 0.98, 'brake_friction': 0.96,
                         'lateral_friction': 0.4, 'steer_rate': 1.5, 'steer_fade': 0.25, 'climb_height': 1.05},
        'flaps': {'cycle_ticks': 1, 'drag_penalty': 0, 'lift_bonus': 0},
        'camera': {'pos': [0.0, 4.5, -18.0], 'cockpit': mp(*EYE[0])},
        'sound': {'volume': 1.1, 'idle_volume': 0.4, 'pitch_min': 0.6, 'pitch_max': 1.1, 'range': 1100},
        'radar': {'range': 0, 'arc': 0, 'sweep_ticks': 14, 'warning_range': 2400},
        'signature': {'radar': 2.2, 'store': 0.2, 'heat': 2.2},
        'countermeasures': {'flares': 120, 'chaff': 120, 'interval_ticks': 8, 'reload_ticks': 320, 'speed': 0.35,
                            'salvo': 6, 'spread': 140},
        'hardpoints': hp,
        'stations': [
            {'name': 'left door', 'pylons': ['left_door'], 'seat': 2, 'bearing': -90, 'traverse': 70, 'elevation': 15,
             'depression': 60, 'traverse_rate': 6, 'elevation_rate': 6, 'bone': 'gun_left', 'barrel': 'gun_left_barrel'},
            {'name': 'right door', 'pylons': ['right_door'], 'seat': 3, 'bearing': 90, 'traverse': 70, 'elevation': 15,
             'depression': 60, 'traverse_rate': 6, 'elevation_rate': 6, 'bone': 'gun_right', 'barrel': 'gun_right_barrel'},
        ],
    }
    json.dump(d, open(out, 'w', encoding='utf-8'), indent=2)


if __name__ == '__main__':
    main(sys.argv[1])
