"""Calculate the opening load and render docs/capacity.md to stdout."""

from __future__ import annotations

from dataclasses import dataclass
from decimal import Decimal


@dataclass(frozen=True)
class Assumptions:
    seats: int = 50_000
    arrivals: int = 1_000_000
    arrival_seconds: int = 60
    poll_seconds: int = 5
    admissions_per_second: int = 200
    seat_reads_per_person: int = 2
    holds_per_person: int = 2
    payment_rate: Decimal = Decimal("0.40")
    payments_per_payer: int = 1
    db_ops_per_seat_read: int = 2
    db_ops_per_hold: int = 2
    db_ops_per_payment: int = 3


@dataclass(frozen=True)
class Load:
    people: int | Decimal
    requests: int | Decimal
    seconds: int | Decimal

    @property
    def rps(self) -> Decimal:
        return Decimal(self.requests) / self.seconds


def calculate(a: Assumptions) -> dict[str, Load]:
    if min(a.arrival_seconds, a.poll_seconds, a.admissions_per_second) <= 0:
        raise ValueError("arrival window, poll interval and admission rate must be positive")
    if not 0 <= a.payment_rate <= 1:
        raise ValueError("payment rate must be between zero and one")
    if min(a.seats, a.arrivals, a.seat_reads_per_person, a.holds_per_person, a.payments_per_payer,
           a.db_ops_per_seat_read, a.db_ops_per_hold, a.db_ops_per_payment) < 0:
        raise ValueError("inventory and request counts must be nonnegative")

    waiting = max(0, a.arrivals - a.admissions_per_second * a.arrival_seconds)
    admission_seconds = max(a.arrival_seconds, Decimal(a.arrivals) / a.admissions_per_second)
    payers = a.arrivals * a.payment_rate
    reads = a.arrivals * a.seat_reads_per_person
    holds = a.arrivals * a.holds_per_person
    payments = payers * a.payments_per_payer
    db_operations = (
        reads * a.db_ops_per_seat_read
        + holds * a.db_ops_per_hold
        + payments * a.db_ops_per_payment
    )
    return {
        "entry": Load(a.arrivals, a.arrivals, a.arrival_seconds),
        "poll": Load(waiting, waiting, a.poll_seconds),
        "seat_read": Load(a.arrivals, reads, admission_seconds),
        "hold": Load(a.arrivals, holds, admission_seconds),
        "payment": Load(payers, payments, admission_seconds),
        "db": Load(a.arrivals, db_operations, admission_seconds),
    }


ROW_LABELS = {
    "entry": "대기열 진입",
    "poll": "순번 확인(폴링)",
    "seat_read": "좌석 조회",
    "hold": "홀드",
    "payment": "모의 결제",
    "db": "DB 작업(SQL 문)",
}


def number(value: int | Decimal) -> str:
    return f"{value:,.2f}".rstrip("0").rstrip(".")


def render_markdown(a: Assumptions) -> str:
    loads = calculate(a)
    rows = "\n".join(
        f"| {ROW_LABELS[key]} | {number(row.people)} | {number(row.requests)} | "
        f"{number(row.seconds)} | {number(row.rps)} |"
        for key, row in loads.items()
    )
    return f"""# 티켓 오픈 트래픽 계산 시트

이 문서는 부하 테스트 전의 계산치다. `python3 scripts/capacity.py > docs/capacity.md`로 다시 생성한다.

표의 모의 결제와 DB 작업은 6장 이전 단일 호출 흐름을 가정한 값이다. 6장부터는 결제 요청과 콜백이 별도 호출이며, 아래 수치에는 추가 요청과 SQL이 반영되어 있지 않다.

## 입력값

- [가정] 좌석 {a.seats:,}석. 성공한 예매 한 건당 좌석 한 석을 판매한다.
- [가정] 오픈 후 {a.arrival_seconds}초 안에 {a.arrivals:,}명이 접속하고, 각자 대기열에 한 번 진입한다.
- [가정] 대기 중인 사람은 {a.poll_seconds}초마다 순번을 한 번 확인한다.
- [가정] 오픈 시점부터 대기 인원이 있는 동안 초당 최대 {a.admissions_per_second:,}명을 입장시킨다. 계산에는 오픈 구간에 도착이 고르게 분포한다고 본다.
- [가정] 입장한 사람은 좌석 조회 {a.seat_reads_per_person}회, 홀드 {a.holds_per_person}회를 요청한다. 입장 인원의 {number(a.payment_rate * 100)}%만 모의 결제를 {a.payments_per_payer}회 요청한다.
- [가정] 좌석 조회당 SQL {a.db_ops_per_seat_read}건(공연 존재 확인·좌석 읽기), 홀드당 {a.db_ops_per_hold}건(좌석 잠금·갱신), 모의 결제당 {a.db_ops_per_payment}건(좌석 잠금·예매 추가·좌석 갱신)으로 잡는다. 대기열·폴링의 DB 작업, 공연 목록, 재시도와 트랜잭션 제어문은 이 합계에서 제외한다.
- [가정] 좌석 소진으로 요청이 줄어드는 효과는 반영하지 않는다. 조회·홀드·결제 요청이 입장 처리 기간에 고르게 발생한다고 본다.

## 계산 결과

| 작업 | 사람 수(명) | 요청 수(건) | 기간(초) | 초당 요청 수 |
| --- | ---: | ---: | ---: | ---: |
{rows}

- 대기열 진입은 전체 접속자 수를 오픈 구간의 길이로 나눈 평균이다.
- 폴링은 오픈 구간 끝의 대기 인원(접속자 − 오픈 구간의 최대 입장 인원, 최소 0)이 폴링 한 주기에 각각 한 번 요청한다고 계산한다. 표의 요청 수는 그 한 주기에 해당한다. 같은 순간에 몰리는 요청량은 별도로 측정한다.
- 입장 처리 기간은 `max(오픈 구간, 접속자 ÷ 초당 입장 인원)`이다. 좌석 조회·홀드·결제는 각 대상 인원에 1인당 요청 수를 곱한 뒤 이 기간으로 나눈다. DB 행은 입장 대상자 기준이며 요청 수와 초당 요청 수는 각각 SQL 문 건수와 초당 SQL 문 건수다.
- 모의 결제 행은 시도 수다. 계산상 시도는 {number(loads['payment'].requests)}건이지만 성공 예매는 재고 {a.seats:,}석을 넘을 수 없다. 충돌·실패가 포함된 실제 SQL 건수는 계측으로 확인한다.

| 실측 항목 | 서버 1대 기준 처리량 |
| --- | --- |
| 목표 지연 시간과 오류율을 만족하는 처리량(req/s) | [실측 필요] |
"""


if __name__ == "__main__":
    print(render_markdown(Assumptions()), end="")
