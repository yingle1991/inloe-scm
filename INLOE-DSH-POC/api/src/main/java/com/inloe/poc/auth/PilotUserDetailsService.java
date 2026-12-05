package com.inloe.poc.auth;

import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

@Service
public class PilotUserDetailsService implements UserDetailsService {

    private final AuthRepository repository;

    public PilotUserDetailsService(AuthRepository repository) {
        this.repository = repository;
    }

    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        String normalized = username == null ? "" : username.trim();
        return repository.findByUsername(normalized)
                .orElseThrow(() -> new UsernameNotFoundException("账号或密码错误"));
    }
}
