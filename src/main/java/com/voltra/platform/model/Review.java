package com.voltra.platform.model;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "reviews")
public class Review {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "charger_id", nullable = false)
    private ChargerStation charger;

    @Column(nullable = false)
    private Long driverId;

    @Column(nullable = false, length = 100)
    private String driverName;

    @Column(length = 80)
    private String vehicleModel;

    @Column(nullable = false)
    private Integer rating;

    @Column(nullable = false, length = 500)
    private String comment;

    @Column(nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(unique = true)
    private Long bookingId;

    @Column(nullable = false)
    private Boolean verifiedSession = true;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public ChargerStation getCharger() { return charger; }
    public void setCharger(ChargerStation charger) { this.charger = charger; }
    public Long getDriverId() { return driverId; }
    public void setDriverId(Long driverId) { this.driverId = driverId; }
    public String getDriverName() { return driverName; }
    public void setDriverName(String driverName) { this.driverName = driverName; }
    public String getVehicleModel() { return vehicleModel; }
    public void setVehicleModel(String vehicleModel) { this.vehicleModel = vehicleModel; }
    public Integer getRating() { return rating; }
    public void setRating(Integer rating) { this.rating = rating; }
    public String getComment() { return comment; }
    public void setComment(String comment) { this.comment = comment; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public Long getBookingId() { return bookingId; }
    public void setBookingId(Long bookingId) { this.bookingId = bookingId; }
    public Boolean getVerifiedSession() { return verifiedSession; }
    public void setVerifiedSession(Boolean verifiedSession) { this.verifiedSession = verifiedSession; }
}
