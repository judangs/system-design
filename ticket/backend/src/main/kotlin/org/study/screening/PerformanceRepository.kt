package org.study.screening

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

@Entity
@Table(name = "performances")
class PerformanceEntity(
    @Id val id: String,
    val title: String,
    @Column(name = "starts_at") val startsAt: Instant,
) {
    fun toPerformance() = Performance(id, title, startsAt)
}

interface PerformanceRepository : JpaRepository<PerformanceEntity, String> {
    @Query("SELECT p FROM PerformanceEntity p WHERE p.id NOT LIKE 'local-demo-%' ORDER BY p.id")
    fun listPublicCatalog(): List<PerformanceEntity>

    @Modifying
    @Query(value = """
        INSERT INTO performances (id, title, starts_at)
        SELECT :id, title, starts_at FROM performances WHERE id = :seedId
        ON CONFLICT (id) DO NOTHING
    """, nativeQuery = true)
    fun insertDemoPerformance(@Param("id") id: String, @Param("seedId") seedId: String): Int
}
