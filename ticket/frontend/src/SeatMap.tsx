import type { Seat } from "./api/client";

const labels = {
  AVAILABLE: { full: "선택 가능", compact: "가능" },
  HELD: { full: "홀드", compact: "홀드" },
  SOLD: { full: "판매 완료", compact: "판매" },
} satisfies Record<Seat["status"], { full: string; compact: string }>;

type Props = {
  seats: Seat[];
  selected: string | null;
  processing: boolean;
  readOnly: boolean;
  onSelect: (seat: Seat) => void;
};

export function SeatMap({ seats, selected, processing, readOnly, onSelect }: Props) {
  const rows = [...new Set(seats.map((seat) => seat.row))].sort((left, right) => left.localeCompare(right, "ko", { numeric: true }));
  const columns = Math.max(10, ...seats.map((seat) => seat.number));
  const split = Math.ceil(columns / 2);
  const numbered = Array.from({ length: columns }, (_, index) => index + 1);
  const zones = [
    { title: "왼쪽 구역", columns: numbered.slice(0, split) },
    { title: "오른쪽 구역", columns: numbered.slice(split) },
  ];
  const byPosition = new Map(seats.map((seat) => [JSON.stringify([seat.row, seat.number]), seat] as const));

  return (
    <>
      <ul className="legend" aria-label="좌석 상태 범례">
        {Object.entries(labels).map(([status, label]) => (
          <li key={status}><span className="legend-dot" data-status={status} aria-hidden="true" />{label.full}</li>
        ))}
      </ul>
      <p className="map-scroll-hint">좌우로 밀어서 전체 좌석을 볼 수 있어요.</p>
      <div className="seat-scroll" role="region" aria-label="좌석 배치도" tabIndex={0} aria-busy={processing}>
        <div className="seat-plan">
          <div className="stage"><span>무대</span></div>
          <div className="seat-zones">
            {zones.map((zone) => (
              <section className="seat-zone" key={zone.title} aria-label={zone.title}>
                <h3>{zone.title}</h3>
                <div className="seat-row seat-column-labels" aria-hidden="true">
                  <span>열</span>
                  {zone.columns.map((number) => <span key={number}>{number}</span>)}
                </div>
                {rows.map((row) => (
                  <div className="seat-row" key={row}>
                    <span className="row-label" aria-hidden="true">{row}</span>
                    {zone.columns.map((number) => {
                      const seat = byPosition.get(JSON.stringify([row, number]));
                      if (!seat) return <span className="seat-gap" key={number} aria-hidden="true" />;
                      const mine = selected === seat.id;
                      const status = mine ? "HELD" : seat.status;
                      const label = mine ? "내가 홀드한 좌석" : labels[status].full;
                      return (
                        <button key={number} type="button" className="seat" data-status={status} data-selected={mine}
                          disabled={processing || readOnly || status !== "AVAILABLE"}
                          aria-label={`${seat.id} ${label}`} onClick={() => onSelect(seat)}>
                          <strong>{seat.id}</strong><span>{mine ? "내 홀드" : labels[status].compact}</span>
                        </button>
                      );
                    })}
                  </div>
                ))}
              </section>
            ))}
          </div>
        </div>
      </div>
    </>
  );
}
