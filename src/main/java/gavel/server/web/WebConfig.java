package gavel.server.web;

import java.util.List;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;


/**
 * Small additions to Spring MVC's default set-up.
 *
 * <p>Implementing {@link WebMvcConfigurer} lets us add to Spring Boot's auto-configuration
 * without replacing it. Here we register {@link AccountResolver}, so controller methods can
 * take an {@code Account} parameter.
 *
 * <p>No CORS (cross-origin) settings are needed: CORS is a browser rule, and the client is a
 * Java program, not a web page.
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

	private final AccountResolver accountResolver;

	public WebConfig(AccountResolver accountResolver) {
		this.accountResolver = accountResolver;
	}

	@Override
	public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
		resolvers.add(accountResolver);
	}
}
