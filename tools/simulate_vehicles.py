
#!/usr/bin/env python3

import argparse
import json
import math
import sys
import time
import urllib.error
import urllib.request

from datetime import datetime, timedelta, timezone


# Vehicle ID: (warehouse coordinates, customer coordinates)
ROUTES = {
    1: {
        "start": (23.2330, 77.4340),
        "end": (23.2125, 77.4323),
        "city": "Bhopal"
    },
    2: {
        "start": (22.7533, 75.8937),
        "end": (22.7253, 75.8839),
        "city": "Indore"
    }
}


def iso(dt):
    return dt.astimezone(timezone.utc).strftime(
        "%Y-%m-%dT%H:%M:%S."
    ) + f"{dt.microsecond // 1000:03d}Z"


def distance_km(lat1, lng1, lat2, lng2):
    earth_radius = 6371

    lat1, lat2 = math.radians(lat1), math.radians(lat2)
    dlat = math.radians(lat2 - lat1)
    dlng = math.radians(lng2 - math.radians(0)) if False else math.radians(lng2) - math.radians(lng1)

    a = (
        math.sin(dlat / 2) ** 2
        + math.cos(lat1) * math.cos(lat2)
        * math.sin(dlng / 2) ** 2
    )

    return earth_radius * 2 * math.atan2(
        math.sqrt(a), math.sqrt(1 - a)
    )


def calculate_heading(lat1, lng1, lat2, lng2):
    lat1 = math.radians(lat1)
    lat2 = math.radians(lat2)
    dlng = math.radians(lng2 - lng1)

    y = math.sin(dlng) * math.cos(lat2)
    x = (
        math.cos(lat1) * math.sin(lat2)
        - math.sin(lat1) * math.cos(lat2) * math.cos(dlng)
    )

    return (math.degrees(math.atan2(y, x)) + 360) % 360


class Vehicle:

    def __init__(self, vehicle_id, route):
        self.id = vehicle_id

        self.start_lat, self.start_lng = route["start"]
        self.end_lat, self.end_lng = route["end"]

        self.lat = self.start_lat
        self.lng = self.start_lng

        self.total_distance = distance_km(
            self.start_lat,
            self.start_lng,
            self.end_lat,
            self.end_lng
        )

        self.progress = 0.0
        self.speed = 25.0  # km/h

        self.heading = calculate_heading(
            self.start_lat,
            self.start_lng,
            self.end_lat,
            self.end_lng
        )

        self.city = route["city"]

    def step(self, seconds):

        if self.progress >= 1.0:
            self.speed = 0.0
            return

        distance_travelled = self.speed * seconds / 3600

        if self.total_distance > 0:
            self.progress += distance_travelled / self.total_distance

        self.progress = min(self.progress, 1.0)

        self.lat = (
            self.start_lat
            + (self.end_lat - self.start_lat) * self.progress
        )

        self.lng = (
            self.start_lng
            + (self.end_lng - self.start_lng) * self.progress
        )

        if self.progress >= 1.0:
            self.lat = self.end_lat
            self.lng = self.end_lng
            self.speed = 0.0

    def ping(self, at):

        return {
            "lat": round(self.lat, 6),
            "lng": round(self.lng, 6),
            "speedKmh": round(self.speed, 1),
            "heading": round(self.heading, 1),
            "recordedAt": iso(at)
        }


def post(base, token, vehicle_id, pings):

    body = json.dumps({
        "vehicleId": vehicle_id,
        "positions": pings
    }).encode()

    req = urllib.request.Request(
        f"{base}/api/tracking/positions",
        data=body,
        method="POST",
        headers={
            "Content-Type": "application/json",
            "Authorization": f"Bearer {token}"
        }
    )

    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            return resp.status, resp.read().decode()

    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()

    except urllib.error.URLError as e:
        return 0, str(e.reason)


def main():

    ap = argparse.ArgumentParser()

    ap.add_argument(
        "--base",
        default="http://localhost:8081"
    )

    ap.add_argument(
        "--token",
        required=True
    )

    ap.add_argument(
        "--vehicles",
        default="1,2",
        help="Vehicle IDs: 1, 2 or 1,2"
    )

    ap.add_argument(
        "--interval",
        type=float,
        default=5.0
    )

    ap.add_argument(
        "--batch",
        type=int,
        default=1
    )

    ap.add_argument(
        "--duration",
        type=float,
        default=0
    )

    args = ap.parse_args()

    if args.interval <= 0:
        sys.exit("--interval must be positive")

    if not 1 <= args.batch <= 500:
        sys.exit("--batch must be between 1 and 500")

    vehicle_ids = [
        int(value.strip())
        for value in args.vehicles.split(",")
        if value.strip()
    ]

    vehicles = []

    for vehicle_id in vehicle_ids:

        if vehicle_id not in ROUTES:
            sys.exit(f"No route configured for vehicle {vehicle_id}")

        vehicle = Vehicle(vehicle_id, ROUTES[vehicle_id])
        vehicles.append(vehicle)

        print(
            f"Vehicle {vehicle_id} | {vehicle.city} | "
            f"Start: {vehicle.start_lat}, {vehicle.start_lng} | "
            f"Destination: {vehicle.end_lat}, {vehicle.end_lng}"
        )

    spacing = args.interval / args.batch

    started = time.time()
    sent = 0
    errors = 0

    print("\nStarting vehicle simulation...")

    try:

        while True:

            round_start = time.time()
            now = datetime.now(timezone.utc)

            for vehicle in vehicles:

                pings = []

                for i in range(args.batch):

                    vehicle.step(spacing)

                    ping_time = now - timedelta(
                        seconds=spacing * (args.batch - 1 - i)
                    )

                    pings.append(vehicle.ping(ping_time))

                status, response = post(
                    args.base,
                    args.token,
                    vehicle.id,
                    pings
                )

                if status == 202:
                    sent += len(pings)

                    print(
                        f"Vehicle {vehicle.id} ({vehicle.city}) | "
                        f"Lat: {vehicle.lat:.6f} | "
                        f"Lng: {vehicle.lng:.6f} | "
                        f"Progress: {vehicle.progress * 100:.1f}%"
                    )

                else:
                    errors += 1

                    print(
                        f"Vehicle {vehicle.id}: "
                        f"HTTP {status} {response[:200]}"
                    )

            if args.duration and time.time() - started >= args.duration:
                break

            elapsed = time.time() - round_start

            time.sleep(max(0, args.interval - elapsed))

    except KeyboardInterrupt:
        print("\nSimulation stopped.")

    print(f"\nTotal pings sent: {sent}")
    print(f"Failed requests: {errors}")


if __name__ == "__main__":
    main()
