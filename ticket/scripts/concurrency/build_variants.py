"""Build isolated ticket JARs for the lock regression and HTTP benchmark."""

import argparse
from pathlib import Path
import shutil
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[2]
MODES = ("locked", "unlocked", "conditional")
BOOKING_PACKAGE = Path("src/main/kotlin/org/study/booking")
SCREENING_PACKAGE = Path("src/main/kotlin/org/study/screening")

LOCK_ANNOTATION = "    @Lock(LockModeType.PESSIMISTIC_WRITE)\n"
HOLD_BODY = """    @Transactional
    fun hold(performanceId: String, seatId: String, userId: String): Hold {
        localDemo?.requireOpen(performanceId, forWrite = true)
        val seat = lockSeat(performanceId, seatId)
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val status = seat.statusAt(now)
        if (status == SeatStatus.HELD && seat.heldBy == userId) {
            return Hold(requireNotNull(seat.holdId), performanceId, seatId, requireNotNull(seat.expiresAt), created = false)
        }
        if (status != SeatStatus.AVAILABLE) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Seat is already held or sold")
        }

        val hold = Hold(UUID.randomUUID(), performanceId, seatId, now.plus(Duration.ofMinutes(5)))
        seat.placeHold(hold.id, userId, hold.expiresAt)
        return hold
    }
"""
COORDINATED_HOLD_BODY = HOLD_BODY.replace(
    "        val hold = Hold(",
    "        coordinateStaleHoldReads(performanceId, seatId, userId)\n        val hold = Hold(",
)
READ_COORDINATOR = """    // Diagnostic only: keep one fixture seat and rendezvous after the unlocked read.
    private val holdReadGate = AtomicReference<Pair<SeatKey, CountDownLatch>?>(null)

    private fun coordinateStaleHoldReads(performanceId: String, seatId: String, userId: String) {
        if (!performanceId.startsWith("concurrency-") || !userId.startsWith("user-")) return

        val seat = SeatKey(performanceId, seatId)
        val gate = requireNotNull(holdReadGate.updateAndGet { current ->
            if (current?.first == seat) current else seat to CountDownLatch(2)
        }).second
        gate.countDown()
        try {
            gate.await(2, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

"""
CONDITIONAL_HOLD_BODY = """    @Transactional(isolation = Isolation.READ_COMMITTED)
    fun hold(performanceId: String, seatId: String, userId: String): Hold {
        localDemo?.requireOpen(performanceId, forWrite = true)
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val hold = Hold(UUID.randomUUID(), performanceId, seatId, now.plus(Duration.ofMinutes(5)))
        if (seats.tryHold(performanceId, seatId, hold.id, userId, now, hold.expiresAt) == 1) {
            return hold
        }

        val seat = seats.findById(SeatKey(performanceId, seatId)).orElse(null)
        if (seat == null) {
            if (!performances.existsById(performanceId)) {
                throw ResponseStatusException(HttpStatus.NOT_FOUND, "Performance not found")
            }
            throw ResponseStatusException(HttpStatus.NOT_FOUND, "Seat not found")
        }
        if (seat.statusAt(now) == SeatStatus.HELD && seat.heldBy == userId) {
            return Hold(requireNotNull(seat.holdId), performanceId, seatId, requireNotNull(seat.expiresAt), created = false)
        }
        throw ResponseStatusException(HttpStatus.CONFLICT, "Seat is already held or sold")
    }
"""
CONDITIONAL_UPDATE = """    @Modifying
    @Query(
        \"\"\"
        UPDATE SeatEntity s
        SET s.status = org.study.screening.SeatStatus.HELD,
            s.holdId = :holdId, s.heldBy = :userId, s.expiresAt = :expiresAt
        WHERE s.seatKey.performanceId = :performanceId AND s.seatKey.seatId = :seatId
          AND (s.status = org.study.screening.SeatStatus.AVAILABLE
               OR (s.status = org.study.screening.SeatStatus.HELD AND s.expiresAt <= :now))
        \"\"\",
    )
    fun tryHold(
        @Param("performanceId") performanceId: String,
        @Param("seatId") seatId: String,
        @Param("holdId") holdId: UUID,
        @Param("userId") userId: String,
        @Param("now") now: Instant,
        @Param("expiresAt") expiresAt: Instant,
    ): Int

"""


def rewrite(path, old, new):
    source = path.read_text(encoding="utf-8")
    if source.count(old) != 1:
        raise ValueError(f"{path.name}: variant anchor changed; review the mutation before benchmarking")
    path.write_text(source.replace(old, new), encoding="utf-8")


def prepare_variant(project, mode, coordinate_unlocked=False):
    if coordinate_unlocked and mode != "unlocked":
        raise ValueError("Only the unlocked diagnostic can coordinate stale reads")

    source = ROOT / "backend"
    for path in ("build.gradle.kts", "settings.gradle.kts", "gradlew"):
        shutil.copy2(source / path, project / path)
    for path in ("gradle", "src"):
        shutil.copytree(source / path, project / path)

    repository = project / SCREENING_PACKAGE / "SeatRepository.kt"
    service = project / BOOKING_PACKAGE / "BookingService.kt"
    seat_repository_import = "import org.study.screening.SeatRepository\n"
    if coordinate_unlocked or mode == "conditional":
        rewrite(service, seat_repository_import, "import org.study.screening.SeatKey\n" + seat_repository_import)

    if mode == "unlocked":
        rewrite(repository, LOCK_ANNOTATION, "")
        if coordinate_unlocked:
            uuid_import = "import java.util.UUID\n"
            rewrite(
                service,
                uuid_import,
                uuid_import
                + "import java.util.concurrent.CountDownLatch\n"
                + "import java.util.concurrent.TimeUnit\n"
                + "import java.util.concurrent.atomic.AtomicReference\n",
            )
            rewrite(service, HOLD_BODY, READ_COORDINATOR + COORDINATED_HOLD_BODY)
    elif mode == "conditional":
        rewrite(repository, LOCK_ANNOTATION, CONDITIONAL_UPDATE + LOCK_ANNOTATION)

        transaction_import = "import org.springframework.transaction.annotation.Transactional\n"
        isolation_import = "import org.springframework.transaction.annotation.Isolation\n"
        if isolation_import not in service.read_text(encoding="utf-8"):
            rewrite(service, transaction_import, isolation_import + transaction_import)
        rewrite(service, HOLD_BODY, CONDITIONAL_HOLD_BODY)


def build(mode, output_dir, coordinate_unlocked=False):
    artifact = "unlocked-coordinated" if coordinate_unlocked else mode
    with tempfile.TemporaryDirectory(prefix=f"ticket-{artifact}-") as temporary:
        project = Path(temporary)
        prepare_variant(project, mode, coordinate_unlocked)
        subprocess.run(
            [str(project / "gradlew"), "--no-daemon", "bootJar"],
            cwd=project,
            check=True,
        )
        (jar,) = (project / "build/libs").glob("*.jar")
        output_dir.mkdir(parents=True, exist_ok=True)
        return shutil.copy2(jar, output_dir / f"{artifact}.jar")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=MODES)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument(
        "--coordinate-unlocked",
        action="store_true",
        help="For unlocked RED diagnostics only: align two available-seat reads per JVM",
    )
    args = parser.parse_args()
    if args.coordinate_unlocked and args.mode != "unlocked":
        parser.error("--coordinate-unlocked requires unlocked mode")
    print(build(args.mode, args.output_dir, args.coordinate_unlocked))


if __name__ == "__main__":
    main()
