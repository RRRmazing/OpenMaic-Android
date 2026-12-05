"""A local deterministic OpenAI Chat Completions provider for OpenMAIC integration tests."""
import argparse
import json
import re
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


def dump(data):
    return json.dumps(data, ensure_ascii=False, separators=(",", ":"))


def event(kind, **values):
    return dict(type=kind, **values)


def action(name, **params):
    return event("action", name=name, params=params)


def text(content):
    return event("text", content=content)


def response(body):
    messages = body.get("messages", [])
    system = " ".join(str(m.get("content", "")) for m in messages if m["role"] == "system")
    prior_tools = [call["function"]["name"] for m in messages for call in m.get("tool_calls", [])]

    if "director of an in-class" in system:
        teacher = re.search(r'- id: "([^"]+)", name: "[^"]+", role: teacher', system)
        student = re.search(r'- id: "([^"]+)", name: "[^"]+", role: student', system)
        if "call_agent" not in prior_tools:
            if any("Stop this stream" in str(message.get("content", "")) for message in messages):
                time.sleep(14)
            return None, ("call_agent", dict(agentId=teacher[1] if teacher else "default-1",
                                             instruction="Explain how leaves use light and draw a board note."))
        if "Session type: discussion" in system and student and prior_tools.count("call_agent") == 1:
            return None, ("call_agent", dict(agentId=student[1],
                                             instruction="Add a classmate's question about the shade."))
        if "cue_user" not in prior_tools:
            return None, ("cue_user", dict(prompt="接下来想看哪一部分？", options=["叶片的作用", "继续上课"]))
        return "Turn finished.", None

    if "# Classroom Role" in system or "# Output Format (CRITICAL)" in system:
        if "You are 小满." in system:
            return dump([text("我想比较同一株植物在阴影和阳光下的表现。")]), None
        return dump([
            action("wb_open"),
            action("wb_draw_text", content="光能 → 化学能", x=100, y=110, width=700, height=85, fontSize=58,
                   color="#5832BA", elementId="photo-equation"),
            text("叶片通过叶绿素吸收光能，"),
            text("并把二氧化碳和水转化为有机物。"),
        ]), None

    if "Outline Generator" in system:
        outlines = [
            dict(id="scene_1", type="slide", order=1, title="光合作用与叶片",
                 description="理解叶片如何利用光能。", keyPoints=["叶绿素", "光能", "化学能"]),
            dict(id="scene_2", type="quiz", order=2, title="理解检查",
                 description="检查光合作用的关键概念。", keyPoints=["能量", "原料", "产物"],
                 quizConfig=dict(questionCount=3, difficulty="medium",
                                 questionTypes=["single", "multiple", "short_answer"])),
        ]
        if "Interactive Mode Outline Generator" in system:
            outlines.insert(1, dict(id="scene_widget", type="interactive", order=2, title="光照实验",
                                    description="改变光照观察反应。", keyPoints=["光照", "观测", "比较"],
                                    widgetType="simulation", widgetOutline=dict(concept="光照", keyVariables=["光照"])))
            outlines[-1]["order"] = 3
        return dump(dict(courseTitle="光合作用验证课", languageDirective="使用简体中文讲解。解释关键概念。",
                         outlines=outlines)), None

    if "Slide Content Generator" in system:
        return dump(dict(background=dict(type="solid", color="#F8F5FF"), elements=[
            dict(id="photo-title", type="text", left=65, top=65, width=850, height=105, rotate=0,
                 defaultColor="#22174A", defaultFontName="sans-serif",
                 content='<p style="font-size:54px;font-weight:bold">叶片如何储存光能？</p>'),
            dict(id="photo-text", type="text", left=65, top=215, width=850, height=180, rotate=0,
                 defaultColor="#50379A", defaultFontName="sans-serif",
                 content='<p style="font-size:33px">光能 + 水 + 二氧化碳 → 有机物 + 氧气</p>'),
        ])), None

    if "Quiz Content Generator" in system:
        return dump([
            dict(id="q1", type="single", question="光合作用直接利用哪种能量？",
                 options=[dict(label="光能", value="A"), dict(label="机械能", value="B")],
                 answer=["A"], hasAnswer=True, analysis="叶绿素吸收光。", points=10),
            dict(id="q2", type="multiple", question="哪两项是光合作用的原料？",
                 options=[dict(label="水", value="A"), dict(label="二氧化碳", value="B"), dict(label="氧气", value="C")],
                 answer=["A", "B"], hasAnswer=True, analysis="水和二氧化碳是原料。", points=10),
            dict(id="q3", type="short_answer", question="简述叶绿素的作用。",
                 commentPrompt="说明它吸收光能。", analysis="叶绿素吸收光能。", points=10),
        ]), None

    if "Slide Action Generator" in system:
        return dump([action("spotlight", elementId="photo-text"),
                     text("叶片能吸收光，利用这种能量合成有机物。")]), None

    if "Action Generator" in system:
        return dump([text("请动手尝试，再用自己的话解释观察结果。")]), None

    if "educational assessor" in system or "教育评估专家" in system:
        if any("Grade while navigating" in str(message.get("content", "")) for message in messages):
            time.sleep(14)
        return dump(dict(score=8, comment="识别了叶绿素吸收光能的作用。")), None

    if "Generate agent profiles for a multi-agent classroom" in system:
        return dump(dict(agents=[
            dict(name="林老师", role="teacher", persona="善于讲解基础科学。", priority=10,
                 avatar="/avatars/teacher.png", color="#6366F1"),
            dict(name="小叶", role="student", persona="喜欢做实验。", priority=5,
                 avatar="/avatars/curious.png", color="#10B981"),
            dict(name="小光", role="assistant", persona="负责演示实验。", priority=7,
                 avatar="/avatars/thinker.png", color="#EC4899"),
        ])), None

    if re.search(r"\b(simulation|interactive)\b", system, re.I) and re.search(r"\bHTML\b", system):
        return ('<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"></head>'
                '<body><h1>光照实验</h1><button id="light">增加光照</button><p id="answer">弱光</p>'
                '<script>document.querySelector("#light").onclick=()=>{'
                'document.querySelector("#answer").textContent="强光"}</script></body></html>'), None

    print("Unrecognized model prompt:", system[:180], flush=True)
    return "{}", None


class Provider(BaseHTTPRequestHandler):
    def do_POST(self):
        if self.path in ("/test/pause-outline", "/test/resume-outline"):
            self.server.fail_outline = self.path == "/test/pause-outline"
            self.send_response(204)
            self.end_headers()
            return
        if self.path != "/v1/chat/completions":
            self.send_error(404)
            return
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if getattr(self.server, "fail_outline", False) and any(
            "Outline Generator" in str(message.get("content")) and message.get("role") == "system"
            for message in body.get("messages", [])
        ):
            self.send_error(503, "Intentional outline failure for retry verification")
            return
        outcome, tool = response(body)
        print("Fixture reply", tool[0] if tool else (outcome or "")[:95], flush=True)

        meta = dict(id="chatcmpl-openmaic-test", model=body.get("model", "gpt-4o-mini"), created=int(time.time()))
        usage = dict(prompt_tokens=120, completion_tokens=30, total_tokens=150)
        calls = []
        if tool:
            name, arguments = tool
            calls = [dict(id=f"call_{name}_{time.monotonic_ns()}", type="function",
                          function=dict(name=name, arguments=dump(arguments)))]
        reason = "tool_calls" if tool else "stop"

        if not body.get("stream"):
            message = dict(role="assistant", content=outcome)
            if calls:
                message["tool_calls"] = calls
            data = dump(dict(**meta, object="chat.completion", usage=usage,
                             choices=[dict(index=0, message=message, finish_reason=reason)])).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
            return

        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.send_header("Cache-Control", "no-cache")
        self.end_headers()

        def send(delta, finished=None, **extra):
            frame = dict(**meta, object="chat.completion.chunk",
                         choices=[dict(index=0, delta=delta, finish_reason=finished)], **extra)
            self.wfile.write(f"data: {dump(frame)}\n\n".encode())
            self.wfile.flush()

        try:
            send(dict(role="assistant"))
            if calls:
                send(dict(tool_calls=[dict(index=0, **calls[0])]))
            else:
                for index in range(0, len(outcome), 36):
                    send(dict(content=outcome[index:index + 36]))
            send({}, reason, usage=usage)
            self.wfile.write(b"data: [DONE]\n\n")
        except (BrokenPipeError, ConnectionResetError):
            pass


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=8766)
    options = parser.parse_args()
    ThreadingHTTPServer(("127.0.0.1", options.port), Provider).serve_forever()
