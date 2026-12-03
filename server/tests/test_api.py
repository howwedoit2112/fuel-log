import os
import pathlib
import sys
import tempfile
import time

import pytest

TMP = tempfile.mkdtemp(prefix="fuellog-test-")
os.environ["FUEL_DB"] = str(pathlib.Path(TMP) / "test.db")
os.environ["FUEL_MIRROR"] = "off"   # never write test rows to the real NAS mirror

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent.parent))

from fastapi.testclient import TestClient  # noqa: E402

from app import auth, db  # noqa: E402
from app.main import app  # noqa: E402

client = TestClient(app)


@pytest.fixture(scope="module", autouse=True)
def seeded():
    db.init_db()
    c = db.connect()
    h, s, n, r, p = auth.hash_password("password123")
    c.execute(
        "INSERT INTO users (username, display_name, role, pw_hash, pw_salt, pw_n, pw_r, pw_p, is_active, created_at) "
        "VALUES ('derek','Derek Thomas','admin',?,?,?,?,?,1,?)",
        (h, s, n, r, p, int(time.time() * 1000)),
    )
    c.commit()
    c.close()
    yield


def login(username="derek", password="password123"):
    r = client.post("/api/login", json={"username": username, "password": password})
    assert r.status_code == 200, r.text
    return {"Authorization": f"Bearer {r.json()['token']}"}


def test_health():
    assert client.get("/api/health").json()["ok"] is True


def test_login_rejects_bad_password():
    r = client.post("/api/login", json={"username": "derek", "password": "nope"})
    assert r.status_code == 401


def test_login_throttles_after_five_failures():
    for _ in range(5):
        client.post("/api/login", json={"username": "ghost", "password": "x"})
    r = client.post("/api/login", json={"username": "ghost", "password": "x"})
    assert r.status_code == 429


def test_sync_shape():
    h = login()
    body = client.get("/api/sync", headers=h).json()
    assert body["trucks"] == []
    assert body["entries"] == []
    assert body["users"][0]["username"] == "derek"


def test_truck_and_entry_flow():
    h = login()
    t = client.post("/api/trucks", json={"number": "117"}, headers=h).json()
    truck_id = t["id"]

    e1 = client.post("/api/entries", json={
        "truck_id": truck_id, "gallons_milli": 100_000, "mileage": 412_340,
        "client_uuid": "uuid-1",
    }, headers=h)
    assert e1.status_code == 200, e1.text

    # Same client_uuid is idempotent (offline retry must not duplicate).
    again = client.post("/api/entries", json={
        "truck_id": truck_id, "gallons_milli": 100_000, "mileage": 412_340,
        "client_uuid": "uuid-1",
    }, headers=h)
    assert again.json()["duplicate"] is True
    assert again.json()["id"] == e1.json()["id"]

    # A second full fill 400 miles later → 6.0 MPG over 100 gal.
    e2 = client.post("/api/entries", json={
        "truck_id": truck_id, "gallons_milli": 100_000, "mileage": 412_740,
        "client_uuid": "uuid-2",
    }, headers=h)
    assert e2.status_code == 200

    body = client.get("/api/sync", headers=h).json()
    rows = sorted(body["entries"], key=lambda x: x["mileage"])
    assert rows[0]["mpg"] is None
    assert rows[1]["interval_miles"] == 400
    assert abs(rows[1]["mpg"] - 4.0) < 1e-9  # 400 mi / 100 gal


def test_lower_mileage_requires_confirmation():
    h = login()
    truck_id = client.get("/api/sync", headers=h).json()["trucks"][0]["id"]
    r = client.post("/api/entries", json={
        "truck_id": truck_id, "gallons_milli": 50_000, "mileage": 10,
    }, headers=h)
    assert r.status_code == 409
    assert r.json()["error"]["code"] == "confirm_required"

    ok = client.post("/api/entries", json={
        "truck_id": truck_id, "gallons_milli": 50_000, "mileage": 10, "confirm": True,
    }, headers=h)
    assert ok.status_code == 200
    assert ok.json()["odometer_reset"] is True


def test_report_and_csv():
    h = login()
    now = int(time.time() * 1000)
    rep = client.get("/api/reports/summary", params={"from_ms": 0, "to_ms": now + 1000, "group": "truck"},
                     headers=h).json()
    assert rep["totals"]["fills"] == 3
    assert rep["rows"][0]["truck"] == "117"

    csv_body = client.get("/api/reports/export.csv", params={"from_ms": 0, "to_ms": now + 1000},
                          headers=h).text
    assert csv_body.splitlines()[0].startswith("date,time,truck,driver,gallons")
    assert "117" in csv_body
    assert "Derek Thomas" in csv_body


def test_driver_cannot_manage_users():
    h = login()
    created = client.post("/api/users", json={
        "username": "mike", "display_name": "Mike", "password": "password123", "role": "driver",
    }, headers=h)
    assert created.status_code == 200

    driver = login("mike", "password123")
    assert client.get("/api/users", headers=driver).status_code == 200  # read ok
    assert client.post("/api/users", json={
        "username": "x", "display_name": "X", "password": "password123",
    }, headers=driver).status_code == 403


def test_short_password_rejected():
    h = login()
    r = client.post("/api/users", json={"username": "weak", "display_name": "W", "password": "short"},
                    headers=h)
    assert r.status_code == 422


# ------------------------------------------------------------------ registration

def test_register_requires_the_code():
    r = client.post("/api/register", json={
        "username": "buddy", "display_name": "Buddy", "password": "password123", "code": "wrong-code",
    })
    assert r.status_code == 403
    assert r.json()["error"]["code"] == "bad_code"


def test_register_creates_a_working_driver_account():
    h = login()
    code = client.get("/api/signup-code", headers=h).json()["code"]
    assert len(code) >= 8

    r = client.post("/api/register", json={
        "username": "buddy", "display_name": "Buddy Driver",
        "password": "password123", "code": code,
    })
    assert r.status_code == 200, r.text
    assert r.json()["user"]["role"] == "driver"

    # The returned token works immediately.
    me = client.get("/api/me", headers={"Authorization": f"Bearer {r.json()['token']}"})
    assert me.status_code == 200
    assert me.json()["display_name"] == "Buddy Driver"

    # The same account can sign in afterwards.
    assert client.post("/api/login", json={"username": "buddy", "password": "password123"}).status_code == 200


def test_register_rejects_duplicate_and_weak():
    h = login()
    code = client.get("/api/signup-code", headers=h).json()["code"]
    dup = client.post("/api/register", json={
        "username": "buddy", "display_name": "Buddy", "password": "password123", "code": code,
    })
    assert dup.status_code == 409

    weak = client.post("/api/register", json={
        "username": "newguy", "display_name": "New", "password": "short", "code": code,
    })
    assert weak.status_code == 422
