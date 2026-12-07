import AppKit

let lastPages: [Page] = [
    Page(number: 6, heading: "대기열은 들어갈 자격을 부여한다", phase: "Redis · 입장 제어", minutes: "75–95분",
         lead: "번호 발급과 입장 속도 제어를 묶어, 좌석 처리 구간으로 들어올 수 있는 사용자를 제한한다.",
         references: [.init(queueLua, 16), .init(k + "queue/WaitingRoom.kt", 63), .init("docs/queue.md")]) { l in
        let stages = [
            ("번호 발급", "재진입에는 기존 번호"),
            ("차례 도달", "서버 시각으로 순번 갱신"),
            ("입장권", "사용자·회차에 결합"),
            ("좌석 작업", "앱이 자격을 검증")
        ]
        for (index, stage) in stages.enumerated() {
            let x = margin + CGFloat(index) * 367
            l.chip(stage.0, stage.1, x: x, y: 280, width: 327, shade: index == 1 ? rose : mint,
                   color: index == 1 ? copper : teal)
            if index < 3 { l.arrow(x + 332, 314, x + 361, 314) }
        }
        l.note("입장 허용 속도와 도착 속도", "기본값은 초당 200명씩 차례를 열고 5초마다 순번을 확인하는 구성이다. 사용자들이 비슷한 시점에 확인하면 좌석 작업은 순간적으로 몰릴 수 있다.",
               x: margin, y: 400, width: 750, until: 550)
        l.note("Redis 중단", "새 번호와 입장권 발급은 멈춘다. 아직 유효한 입장권은 앱에서 검증하고, PostgreSQL이 살아 있다면 좌석 작업을 이어갈 수 있다.",
               x: 895, y: 400, width: 610, until: 575)
        l.source(queueLua, [16...16, 26...26, 31...34], x: margin, y: 559,
                 width: 950, size: 18, mark: [26, 32, 33], until: 825)
        l.text("원자적인 번호 발급", 1080, 606, 432, 23, family: .bold, tone: teal)
        l.text("이미 발급한 번호를 먼저 읽는다. 새 번호가 필요할 때만 INCR와 사용자별 저장을 하나의 Lua 실행으로 처리한다.",
               1080, 650, 432, 22, until: 813)
    },
    Page(number: 7, heading: "캐시를 지운 뒤에도 오래된 쓰기가 도착한다", phase: "Redis · 캐시와 정합성", minutes: "75–95분",
         lead: "DB 쓰기와 캐시 채우기의 순서가 교차하면, 삭제한 캐시가 이전 조회 결과로 다시 채워질 수 있다.",
         references: [.init(cacheLua, 1), .init(k + "screening/SeatMapCache.kt", 18), .init(k + "booking/SeatTraffic.kt", 23), .init("docs/cache.md")]) { l in
        let boxes = [
            ("조회 A", "이전 세대에서 빈 좌석을 읽음"),
            ("홀드 B", "DB 커밋 후 캐시 세대를 바꿈"),
            ("조회 A", "세대가 달라 캐시 쓰기 거절")
        ]
        for (index, item) in boxes.enumerated() {
            let x = margin + CGFloat(index) * 492
            l.text("0\(index + 1)", x + 13, 295, 72, 20, family: .mono, tone: copper)
            l.chip(item.0, item.1, x: x, y: 335, width: 445,
                   shade: index == 2 ? rose : mint, color: index == 2 ? copper : teal)
            if index < 2 { l.arrow(x + 451, 367, x + 484, 367) }
        }
        l.source(cacheLua, [1...4, 7...7, 11...11], x: margin, y: 466, width: 1015,
                 size: 18, mark: [2, 7], until: 737)
        l.note("허용할 신선도", "캐시 수명은 최대 5초다. 더 이른 홀드 만료가 있다면 그 시각까지만 유지한다.",
               x: 1141, y: 472, width: 368, until: 644)
        l.note("쓰기 경합", "잠정 홀드 표시는 재확인한다. DB가 홀드의 최종 상태를 판정한다.",
               x: 1141, y: 664, width: 368, until: 818)
        l.text("세대가 일치해도 TTL 안의 좌석 표현과 실제 홀드 판정 사이에는 시간이 흐른다.",
               margin, 763, 1014, 21, tone: muted, until: 823)
    },
    Page(number: 8, heading: "예매가 커밋된 뒤 알림은 다시 시도할 수 있다", phase: "Kafka · Outbox와 복구", minutes: "95–115분",
         lead: "예매 확정과 이벤트 기록을 같은 DB 트랜잭션에 둔다. 브로커 중단 동안에는 이벤트가 Outbox에 남는다.",
         references: [.init(booking, 120), .init(k + "events/BookingEventRelay.kt", 38), .init(notifier, 65), .init("docs/events.md")]) { l in
        l.outline(margin, 265, contentWidth, 139, tone: copper)
        l.label("동일 PostgreSQL 트랜잭션", margin + 17, 276, 1355)
        let saved = [("좌석 판매", "SOLD"), ("예매 저장", "확정 예매 한 행"), ("결제 상태", "CONFIRMED"), ("Outbox", "발행 대기 이벤트")]
        for (index, item) in saved.enumerated() {
            l.chip(item.0, item.1, x: margin + 17 + CGFloat(index) * 351, y: 317,
                   width: 332, shade: index == 3 ? rose : mint, color: index == 3 ? copper : teal)
        }
        l.note("발행 확인 뒤 표시하기 전", "브로커에는 도착했을 수 있어 같은 이벤트가 재발행된다.",
               x: margin, y: 437, width: 690, until: 566)
        l.note("알림 저장 뒤 오프셋 커밋 전", "같은 이벤트를 다시 읽어도 이벤트 ID 유일성이 중복 알림을 막는다.",
               x: 824, y: 437, width: 690, until: 566)
        l.source(notifier, [65...66, 70...70, 73...74],
                 x: margin, y: 568, width: 1024, size: 17, mark: [73, 74], until: 828)
        l.prose(["복구 후 알림은 따라잡을 수 있다. 미발행 행의 수와 가장 오래 대기한 이벤트의 나이를 보면 적체를 구분할 수 있다."],
                x: 1144, y: 614, width: 369, until: 817, size: 22)
    },
    Page(number: 9, heading: "병목을 풀면 부하는 어디로 이동할까", phase: "트래픽 · 제어와 확장", minutes: "115–140분",
         lead: "사용자별 속도 제한은 요청 폭주를, 대기열은 진입률을, CPU 기반 HPA는 앱의 처리 여력을 다룬다.",
         references: [.init("docs/infra.md", 5), .init("docs/capacity.md", 7), .init("docs/k8s.md", 53), .init("deploy/k8s/hpa.yaml", 10)]) { l in
        let left = margin, right: CGFloat = 851
        let rw: CGFloat = 661
        l.label("가정 · 대기자 98만 8천 명의 평균 폴링", left, 270, 740)
        l.text("오픈 60초 시점 · 단위 req/s", left, 309, 700, 19, tone: muted)
        let data: [(String, CGFloat, String, NSColor)] = [("5초", 1, "197,600", teal), ("10초", 0.5, "98,800", copper)]
        for (index, item) in data.enumerated() {
            let y = 369 + CGFloat(index) * 83
            l.text(item.0, left, y + 4, 100, 22, family: .bold)
            l.fill(left + 114, y, 430 * item.1, 37, item.3)
            l.text(item.2, left + 125 + 430 * item.1, y + 5, 168, 22, family: .mono, tone: item.3)
        }
        l.line(811, 269, 811, 604)
        l.label("설정 · Pod 수에 따른 DB 연결 예산", right, 270, rw)
        l.text("Pod당 풀 10개, PostgreSQL 한도 100개, 예약 3개", right, 307, rw, 19, tone: muted)
        let budget = [("HPA 최대 3 Pod", "30개", "67개 여유"),
                      ("롤링 중 추가 Pod 포함", "40개", "57개 여유")]
        for (index, item) in budget.enumerated() {
            let y = 366 + CGFloat(index) * 71
            l.line(right, y, right + rw, y)
            l.text(item.0, right, y + 18, 324, 22, family: .bold)
            l.text(item.1, right + 331, y + 16, 132, 23, family: .bold, tone: teal)
            l.text(item.2, right + 464, y + 18, 175, 20, tone: muted)
        }
        l.line(right, 508, right + rw, 508)
        l.prose(["조회 요청은 장애 인스턴스를 우회할 수 있다. 결과가 유실된 결제 요청은 호출자가 동일 키로 재시도한다."],
                x: right, y: 533, width: rw, until: 625, size: 21)
        l.note("폴링을 느리게 하면", "평균 요청은 줄지만 순번을 확인하기까지 기다릴 수 있다. 입장을 더 빨리 열면 좌석 조회와 홀드가 늘어난다.",
               x: left, y: 643, width: 700, until: 824)
        l.note("앱 CPU가 낮고 p95만 높다면", "Pod를 더 띄우기 전에 좌석 행 잠금 대기와 연결 풀 대기를 함께 측정한다.",
               x: right, y: 643, width: rw, until: 824)
    },
    Page(number: 10, heading: "어떤 근거가 설계 판단을 바꿀까", phase: "맺는 글 · 검증 가능한 설계 판단", minutes: "140–150분",
         lead: "한 가지 설계를 고르고 지킬 규칙, 감수할 비용, 판단을 바꿀 증거를 연결한다.",
         references: [.init("docs/study.md", 208), .init("docs/concurrency.md", 18), .init("docs/PRD.md", 13)]) { l in
        let writingX: CGFloat = 405
        let writingWidth: CGFloat = 641
        let prompts = [
            ("유지할 규칙", "어떤 상황에서도 지켜야 하는 상태를 적는다."),
            ("감수하는 비용", "선택한 구조에서 늘어나는 대기나 운영 비용을 적는다."),
            ("다음 검증", "어떤 결과가 나오면 지금의 판단을 바꿀지 적는다.")
        ]
        for (index, item) in prompts.enumerated() {
            let y = 289 + CGFloat(index) * 165
            l.text(item.0, margin, y + 7, 293, 27, family: .bold, tone: teal)
            l.text(item.1, writingX, y, writingWidth, 22, tone: muted)
            l.line(writingX, y + 68, writingX + writingWidth, y + 68)
            l.line(writingX, y + 111, writingX + writingWidth, y + 111)
        }
        let x: CGFloat = 1100
        let w: CGFloat = 414
        l.line(1071, 271, 1071, 797)
        l.label("기록 예시", x, 290, w)
        l.prose(["최종 규칙은 같은 좌석의 판매가 한 번이라는 것이다.",
                 "잠금 대기를 줄이려면 먼저 중복 홀드나 예매가 생기는지 확인한다. 그다음 같은 부하에서 성공 요청 지연과 행 잠금 대기를 비교한다."],
                x: x, y: 337, width: w, until: 606, size: 22)
        l.note("근거의 종류", "코드 확인 · 가정 계산 · 실제 환경 관찰",
               x: x, y: 649, width: w, until: 809, size: 21)
    }
]
