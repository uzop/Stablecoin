package com.stablecoin.wallet.service;

import com.stablecoin.wallet.model.User;
import com.stablecoin.wallet.repository.UserRepository;
import com.stablecoin.wallet.security.JwtUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;

    public String login(String email, String rawPassword) {
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalArgumentException("Invalid email or password"));

        if (!user.isEnabled()) {
            throw new IllegalArgumentException("Account is disabled");
        }

        if (!passwordEncoder.matches(rawPassword, user.getPassword())) {
            throw new IllegalArgumentException("Invalid email or password");
        }

       //  Optional: Enforce KYC
//         if (!user.isKycCompleted()) throw new IllegalStateException("KYC not completed");

        return jwtUtil.generateToken(user.getId(), user.getEmail());
    }
}
