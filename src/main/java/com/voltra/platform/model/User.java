package com.voltra.platform.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "users")
public class User {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String fullName;

    @Column(nullable = false, unique = true, length = 120)
    private String email;

    @JsonIgnore
    @Column(nullable = false)
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Role role;

    @Column(length = 25)
    private String phone;

    @Column(length = 80)
    private String vehicleModel;

    @Column(length = 30)
    private String vehiclePlate;

    @Column(length = 80)
    private String payoutUpi;

    @Column(length = 160)
    private String baseAddress;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal walletBalance = BigDecimal.ZERO;

    @Column(nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private KycStatus kycStatus = KycStatus.UNVERIFIED;

    @Column(length = 40)
    private String kycIdType;

    @Column(length = 40)
    private String kycIdMasked;

    @Column(length = 255)
    private String kycNotes;

    @Column
    private LocalDateTime kycSubmittedAt;

    @Column
    private LocalDateTime kycVerifiedAt;

    @Column(nullable = false)
    private Boolean suspended = false;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getFullName() { return fullName; }
    public void setFullName(String fullName) { this.fullName = fullName; }
    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }
    public String getPasswordHash() { return passwordHash; }
    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }
    public Role getRole() { return role; }
    public void setRole(Role role) { this.role = role; }
    public String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }
    public String getVehicleModel() { return vehicleModel; }
    public void setVehicleModel(String vehicleModel) { this.vehicleModel = vehicleModel; }
    public String getVehiclePlate() { return vehiclePlate; }
    public void setVehiclePlate(String vehiclePlate) { this.vehiclePlate = vehiclePlate; }
    public String getPayoutUpi() { return payoutUpi; }
    public void setPayoutUpi(String payoutUpi) { this.payoutUpi = payoutUpi; }
    public String getBaseAddress() { return baseAddress; }
    public void setBaseAddress(String baseAddress) { this.baseAddress = baseAddress; }
    public BigDecimal getWalletBalance() { return walletBalance; }
    public void setWalletBalance(BigDecimal walletBalance) { this.walletBalance = walletBalance; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public KycStatus getKycStatus() { return kycStatus; }
    public void setKycStatus(KycStatus kycStatus) { this.kycStatus = kycStatus; }
    public String getKycIdType() { return kycIdType; }
    public void setKycIdType(String kycIdType) { this.kycIdType = kycIdType; }
    public String getKycIdMasked() { return kycIdMasked; }
    public void setKycIdMasked(String kycIdMasked) { this.kycIdMasked = kycIdMasked; }
    public String getKycNotes() { return kycNotes; }
    public void setKycNotes(String kycNotes) { this.kycNotes = kycNotes; }
    public LocalDateTime getKycSubmittedAt() { return kycSubmittedAt; }
    public void setKycSubmittedAt(LocalDateTime kycSubmittedAt) { this.kycSubmittedAt = kycSubmittedAt; }
    public LocalDateTime getKycVerifiedAt() { return kycVerifiedAt; }
    public void setKycVerifiedAt(LocalDateTime kycVerifiedAt) { this.kycVerifiedAt = kycVerifiedAt; }
    public Boolean getSuspended() { return suspended; }
    public void setSuspended(Boolean suspended) { this.suspended = suspended; }
}
