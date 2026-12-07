import AppKit

let firstPages: [Page] = [
    Page(number: 1, heading: "같은 좌석은 왜 한 번만 팔릴까", phase: "여는 글 · 시스템의 상태 소유권", minutes: "0–15분",
         lead: "", references: [.init("docs/study.md", 60), .init("docker-compose.yml")]) { l in
        let base = l.repo.appendingPathComponent("docs/study-design-preview/editorial-design-only.png")
        guard let image = NSImage(contentsOf: base)?.cgImage(forProposedRect: nil, context: nil, hints: nil) else {
            fatalError("Missing editorial reference image")
        }
        l.cg.saveGState()
        l.cg.translateBy(x: 0, y: pageHeight)
        l.cg.scaleBy(x: 1, y: -1)
        l.cg.draw(image, in: CGRect(x: 0, y: 0, width: pageWidth, height: pageHeight))
        l.cg.restoreGState()
        l.fill(0, 0, pageWidth, pageHeight, paper.withAlphaComponent(0.20))
        l.text("Ticket 예매 시스템 설계 스터디  /  150분", margin, 121, 800, 22, family: .bold, tone: copper)
        l.text("같은 좌석은 왜\n한 번만 팔릴까", margin - 2, 180, 720, 79, family: .serif, lineSpacing: 12, until: 423)
        l.prose([
            "두 요청이 같은 좌석을 놓고 경쟁하고, 먼저 응답을 받아야 할 쪽의 연결이 끊겼다. 서버가 어떤 값을 읽고 저장해야 최종 판매가 한 건으로 남을까?",
            "이 사례를 따라 잠금, 만료, 대기열, 알림과 부하 제어를 살펴본다. 출발점은 최종 판매를 어느 저장소가 결정하느냐다."
        ], x: margin, y: 478, width: 660, until: 759, size: 27)
        l.line(835, 226, 1436, 226, tone: copper, weight: 1.5)
        l.label("상태가 남는 위치", 835, 246, 601)
        l.chip("앱 A", "첫 번째 홀드 요청", x: 835, y: 292, width: 246, shade: white)
        l.chip("앱 B", "두 번째 홀드 요청", x: 1190, y: 292, width: 246, shade: white)
        l.arrow(961, 369, 1074, 415)
        l.arrow(1308, 369, 1194, 415)
        l.chip("PostgreSQL", "좌석 상태와 확정 예매", x: 969, y: 424, width: 340, shade: mint)
        l.line(835, 534, 1436, 534)
        l.text("Redis   입장 순서와 좌석 접근 경로", 835, 551, 600, 23, family: .bold)
        l.text("Kafka   확정 뒤 알림 전달", 835, 595, 600, 23, family: .bold)
        l.text("01  /  10", margin, 850, 270, 20, family: .mono, tone: copper)
    },
    Page(number: 2, heading: "잠금은 홀드의 순서를, 제약은 판매를 지킨다", phase: "좌석 경합 · 트랜잭션", minutes: "15–40분",
         lead: "두 요청이 같은 좌석 행에 도달하면, 두 번째 요청은 먼저 진행한 트랜잭션의 커밋을 기다린다.",
         references: [.init(booking, 36), .init(seat, 66), .init(r + "db/migration/V1__create_booking_tables.sql", 32)]) { l in
        l.text("요청 A", margin, 335, 155, 24, family: .bold, tone: teal)
        l.text("요청 B", margin, 440, 155, 24, family: .bold, tone: copper)
        let pivot: CGFloat = 949
        l.arrow(260, 355, 1489, 355)
        l.arrow(260, 461, 1489, 461, tone: copper)
        l.dot(364, 355); l.dot(pivot, 355)
        l.dot(520, 461, tone: copper); l.dot(1110, 461, tone: copper)
        l.line(pivot, 366, pivot, 483, tone: copper, dashed: true)
        l.text("좌석 행 잠금", 308, 305, 194, 22, family: .bold, tone: teal)
        l.text("홀드 커밋", 882, 305, 180, 22, family: .bold, tone: teal)
        l.text("잠금 요청", 470, 481, 175, 21, tone: copper)
        l.text("점유 상태를 읽음", 1053, 481, 300, 21, tone: copper)
        l.fill(523, 414, 423, 27, rose)
        l.text("같은 행을 기다리는 구간", 523, 416, 423, 18, tone: copper, align: .center, until: 447)
        l.source(booking, [36...36, 38...38, 45...47, 49...50],
                 x: margin, y: 528, width: 1017, size: 18, mark: [49, 50], until: 823)
        let aside: CGFloat = 1143
        l.label("확정 행의 마지막 기준", aside, 530, 370)
        l.text("UNIQUE (performance_id, seat_id)", aside, 568, 370, 18, family: .mono, tone: teal, until: 636)
        l.prose(["행 잠금은 홀드의 실행 순서를 정한다. 유일성 제약은 같은 좌석의 확정 행이 한 건을 넘지 않게 한다."],
                x: aside, y: 646, width: 370, until: 785, size: 22)
    },
    Page(number: 3, heading: "갱신을 한 번에 끝내면 무엇이 달라질까", phase: "좌석 경합 · 설계 대안", minutes: "15–40분",
         lead: "같은 좌석에 쓰기가 몰릴 때, 행 잠금과 조건부 갱신의 차이를 읽기·시간·경합 비용으로 비교한다.",
         references: [.init("docs/concurrency.md", 12), .init("scripts/concurrency/build_variants.py", 79)]) { l in
        let left = margin
        let right: CGFloat = 819
        let colWidth: CGFloat = 695
        l.fill(left, 270, colWidth, 65, mint)
        l.fill(right, 270, colWidth, 65, rose)
        l.text("현재  /  행 잠금", left + 20, 289, colWidth - 40, 27, family: .bold, tone: teal)
        l.text("후보  /  조건부 UPDATE", right + 20, 289, colWidth - 40, 27, family: .bold, tone: copper)
        l.line(800, 269, 800, 646)
        let dimensions = [
            ("시각을 읽는 지점", "좌석 행을 잠근 뒤 서버 시각을 읽는다.", "갱신을 시도하기 전에 서버 시각을 읽는다."),
            ("결과를 해석하는 지점", "읽은 행으로 자기 홀드와 점유 충돌을 구분한다.", "갱신이 0건이면 조회로 자기 홀드·충돌·없는 좌석을 구분한다."),
            ("경합 비용", "한 좌석에 몰린 요청이 같은 행의 잠금을 기다린다.", "성공 경로의 왕복을 줄일 수 있다. 같은 행의 쓰기 경합은 남는다.")
        ]
        for (i, item) in dimensions.enumerated() {
            let y = 351 + CGFloat(i) * 99
            for (x, detail) in [(left, item.1), (right, item.2)] {
                l.label(item.0, x + 19, y, colWidth - 38)
                l.text(detail, x + 19, y + 31, colWidth - 38, 22, until: y + 91)
                l.line(x, y + 92, x + colWidth, y + 92)
            }
        }
        l.note("같은 500건에서 확인", "홀드 성공 1건·충돌 499건·서버 및 전송 오류 0건이 합격 기준이다. 두 방식의 p50·p95는 미측정이다.",
               x: left, y: 674, width: 887, until: 827)
        l.note("토론", "잠금 대기 중 홀드가 만료되는 경계에서도 두 설계가 같은 결정을 내릴까?",
               x: 1040, y: 674, width: 470, until: 827)
    },
    Page(number: 4, heading: "응답이 유실되면 최초 수락 결과를 재현한다", phase: "결제 · 멱등성", minutes: "40–65분",
         lead: "첫 요청이 이미 저장됐다면, 재시도는 같은 사용자와 키에 저장된 응답을 이어받는다.",
         references: [.init(idem, 23), .init(booking, 64), .init("docs/PRD.md", 5)]) { l in
        l.source(idem, [30...31, 34...35, 40...40, 44...44, 56...57, 60...62],
                 x: margin, y: 266, width: 905, size: 18, mark: [57, 61, 62], until: 805)
        let x: CGFloat = 1035
        let w: CGFloat = 478
        l.label("응답 유실 뒤에 일어나는 일", x, 271, w)
        l.chip("최초 수락", "키와 결제 시도, 최초 결과를 함께 저장", x: x, y: 316, width: w)
        l.arrow(x + w / 2, 394, x + w / 2, 417)
        l.chip("응답 유실", "서버 기록은 커밋된 상태로 남음", x: x, y: 422, width: w, shade: rose, color: copper)
        l.arrow(x + w / 2, 500, x + w / 2, 523)
        l.chip("재시도", "같은 요청이면 저장한 결과 재현", x: x, y: 528, width: w)
        l.prose(["저장된 최초 응답이 PENDING이면, 현재 결제가 확정됐어도 같은 응답을 재현할 수 있다. 최신 상태 확인은 별도의 질문이다."],
                x: x, y: 632, width: w, until: 805, size: 24)
    },
    Page(number: 5, heading: "만료 뒤의 성공은 새 홀드를 바꾸지 않는다", phase: "결제 · 시간 경계", minutes: "40–65분",
         lead: "성공 콜백이 도착하면 서버가 지금의 상태, 원래 홀드 ID, 소유자를 다시 확인한다.",
         references: [.init(seat, 28), .init(booking, 115), .init("backend/src/test/kotlin/org/study/booking/PaymentFlowTests.kt")]) { l in
        let lx = margin, lw: CGFloat = 835
        l.source(seat, [28...28, 32...32, 35...38], x: lx, y: 268, width: lw,
                 size: 18, mark: [37, 38], until: 610)
        l.prose(["4분 59초에는 홀드가 유효하고, 5분 정각부터는 만료로 본다. 5분 1초에 같은 행을 읽어도 statusAt의 판정은 같다.",
                 "홀드를 길게 잡으면 늦은 결제를 받아줄 여지는 커지고, 다음 사용자가 좌석을 얻기까지는 더 오래 걸린다."],
                x: lx, y: 613, width: lw, until: 815, size: 23, gap: 11)
        let x: CGFloat = 966
        let w: CGFloat = 548
        l.label("같은 좌석에 다른 홀드가 생겼을 때", x, 268, w)
        let split: CGFloat = 1192
        l.text("5분 정각", split - 62, 311, 124, 19, family: .bold, tone: copper, align: .center)
        l.line(split, 342, split, 608, tone: copper, dashed: true)
        l.text("A", x, 399, 50, 23, family: .bold, tone: copper)
        l.arrow(x + 64, 416, 1493, 416, tone: copper)
        l.dot(1068, 416, tone: copper); l.dot(1379, 416, tone: copper)
        l.text("결제 대기", 1026, 369, 128, 18, tone: copper)
        l.text("늦은 성공", 1339, 369, 154, 18, tone: copper)
        l.text("REFUND_REQUIRED", 1280, 437, 226, 18, family: .mono, tone: copper)
        l.text("B", x, 536, 50, 23, family: .bold, tone: teal)
        l.arrow(x + 64, 551, 1493, 551)
        l.dot(split, 551); l.dot(1392, 551)
        l.text("새 홀드", split - 60, 504, 120, 18, tone: teal, align: .center)
        l.text("유효한 성공", 1334, 504, 169, 18, tone: teal)
        l.text("CONFIRMED", 1326, 573, 177, 18, family: .mono, tone: teal)
        l.note("도식의 결과", "A의 늦은 성공은 환불 필요로 기록된다. B의 홀드가 유효하면 B의 결제가 확정된다.",
               x: x, y: 658, width: w, until: 818)
    }
]
