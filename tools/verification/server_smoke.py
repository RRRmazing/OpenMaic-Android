"""Check this checkout's OpenMAIC routes with the deterministic model provider."""
import argparse
import http.cookiejar
import json
import time
import urllib.error
import urllib.request


class Api:
    def __init__(self, base):
        self.base = base
        self.client = urllib.request.build_opener(
            urllib.request.ProxyHandler({}), urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar())
        )

    def call(self, route, method="GET", payload=None, headers=None, stream=False):
        if isinstance(payload, dict):
            payload = json.dumps(payload, ensure_ascii=False).encode()
            headers = {"Content-Type": "application/json", **(headers or {})}
        req = urllib.request.Request(self.base + route, data=payload, headers=headers or {}, method=method)
        try:
            with self.client.open(req, timeout=150) as response:
                if stream:
                    return [json.loads(line[5:]) for line in response if line.startswith(b"data:")]
                raw = response.read()
                return json.loads(raw) if raw else {}
        except urllib.error.HTTPError as error:
            raise RuntimeError(f"{method} {route}: {error.code} {error.read().decode()[:1200]}") from error

    def poll(self, run_id, states, seconds=180):
        end = time.monotonic() + seconds
        previous = None
        while time.monotonic() < end:
            run = self.call(f"/api/generation-runs/{run_id}")["run"]
            state = run["state"]
            if state != previous:
                print("OpenMAIC run state:", state, run.get("step"), flush=True)
                previous = state
            if state in states:
                return run
            if state in ("paused", "ended"):
                raise AssertionError(run.get("error", state))
            time.sleep(1.8)
        raise TimeoutError(f"The run did not reach {states}. Last state: {previous}")


def verify(args):
    api = Api(args.base)
    status = api.call("/api/access-code/status")
    if status.get("enabled"):
        assert api.call("/api/access-code/verify", "POST", {"code": args.access_code})["valid"]
    assert api.call("/api/health")["status"] == "ok"
    api.call("/api/stages")
    material = api.call("/api/materials", "POST", b"Leaves convert light energy into chemical energy.",
                        {"Content-Type": "text/plain", "x-material-filename": "openmaic-verification.txt"})
    job = {
        "requirement": "Photosynthesis. Teach photosynthesis in Chinese with a lesson and a quiz.",
        "materialIds": [material["materialId"]], "outlineReview": "wait", "interactive": True,
    }
    if args.model_fixture:
        provider = Api(args.model_fixture)
        provider.call("/test/pause-outline", "POST", {})
        try:
            created = api.call("/api/generation-runs", "POST", job)["run"]
            failed = api.poll(created["id"], {"paused"})
            assert failed["error"]["step"] == "outline"
        finally:
            provider.call("/test/resume-outline", "POST", {})
        api.call(f"/api/generation-runs/{created['id']}/retry", "POST", {"commandId": "server-smoke-retry"})
        print("PASS Real OpenMAIC paused task and retry", flush=True)
    else:
        created = api.call("/api/generation-runs", "POST", job)["run"]
    pending = api.poll(created["id"], {"awaiting_outline_confirmation"})
    outline = pending["outline"]
    outline["outlines"][0]["title"] = "叶片与光能"
    api.call(f"/api/generation-runs/{created['id']}/confirm-outline", "POST", {
        "commandId": "server-smoke-confirm", "outlineRevision": outline["revision"], "outlines": outline["outlines"],
    })
    complete = api.poll(created["id"], {"completed"})
    stage_id = complete["stageId"]
    stage_route = f"/api/stages/{stage_id}"
    document = api.call(stage_route)
    other_owner = Api(args.base)
    if status.get("enabled"):
        other_owner.call("/api/access-code/verify", "POST", {"code": args.access_code})
    assert not any(stage["id"] == stage_id for stage in other_owner.call("/api/stages")["stages"])
    assert {"slide", "quiz"} <= {scene["type"] for scene in document["scenes"]}
    assert document["scenes"][0]["title"] == "叶片与光能"
    grade = api.call("/api/quiz-grade", "POST", {
        "question": "叶绿素如何作用？", "userAnswer": "吸收光能", "points": 10, "language": "zh-CN",
    })
    assert grade["score"] == 8, grade
    print("PASS Real OpenMAIC upload, persistent generation, outline edit, served scenes and short-answer grading",
          flush=True)

    stage = document["stage"]
    agents = stage.get("generatedAgentConfigs", [])
    board_actions = ["wb_open", "wb_close", "wb_draw_text", "wb_clear", "spotlight", "laser"]
    frames = api.call("/api/chat/pi", "POST", {
        "messages": [{"id": "test-question", "role": "user",
                      "parts": [{"type": "text", "text": "画出光合作用的能量转换。"}]}],
        "storeState": {"stage": stage, "scenes": document["scenes"],
                       "currentSceneId": document["scenes"][0]["id"], "mode": "playback", "whiteboardOpen": False},
        "config": {"agentIds": [a["id"] for a in agents] or stage.get("agentIds", ["default-1"]),
                   "agentConfigs": [{**a, "allowedActions": board_actions} for a in agents], "sessionType": "qa",
                   "piEnableWhiteboardTools": True},
        "apiKey": "",
    }, stream=True)
    types = {frame["type"] for frame in frames}
    assert {"agent_start", "text_delta", "action", "cue_user", "done"} <= types, frames
    api.call(stage_route, "PATCH", {"name": "真实后端验证课"})
    assert api.call(stage_route)["stage"]["name"] == "真实后端验证课"
    api.call(stage_route, "DELETE")
    assert not any(stage["id"] == stage_id for stage in api.call("/api/stages")["stages"])
    print("PASS Real OpenMAIC Pi streaming, whiteboard action, cue, course rename and deletion", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--base", default="http://127.0.0.1:3300")
    parser.add_argument("--access-code", default="openmaic-local-verification-2026")
    parser.add_argument("--model-fixture", default="")
    verify(parser.parse_args())
