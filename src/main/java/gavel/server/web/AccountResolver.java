package gavel.server.web;

import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

import gavel.server.service.Account;

/**
 * Lets any controller method simply declare a parameter {@code Account who} and receive the
 * logged-in user (or null if the request carries no valid token).
 *
 * <h2>How</h2>
 * Spring MVC fills controller parameters using "argument resolvers". It already has resolvers
 * for {@code @PathVariable}, {@code @RequestBody} and so on. This class adds one more: for a
 * parameter of type {@link Account}, it reads the {@code Authorization: Bearer <token>} header
 * and looks the token up in the {@link TokenStore}. It is registered in {@code WebConfig}.
 *
 * <h2>Why return null instead of refusing here?</h2>
 * Because the rule "you must be logged in" already lives in {@code AuctionHouse} (it throws
 * {@code ServiceException(UNAUTHENTICATED)}, which {@code ApiErrors} turns into HTTP 401), and
 * writing a rule in one place means it cannot be forgotten in another. (Spring Security could do this too, but for one token header it would add far more
 * configuration than it saves.)
 */
@Component
public class AccountResolver implements HandlerMethodArgumentResolver {

	private static final String PREFIX = "Bearer ";

	private final TokenStore tokens;

	/** Constructor injection: Spring passes the TokenStore bean in. */
	public AccountResolver(TokenStore tokens) {
		this.tokens = tokens;
	}

	@Override
	public boolean supportsParameter(MethodParameter parameter) {
		return Account.class.equals(parameter.getParameterType());
	}

	@Override
	public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mav,
			NativeWebRequest request, WebDataBinderFactory binders) {
		return tokens.find(tokenOf(request.getHeader(HttpHeaders.AUTHORIZATION)));
	}

	/** Extracts the token from "Bearer abc123", or returns null. */
	public static String tokenOf(String authorizationHeader) {
		if (authorizationHeader == null || !authorizationHeader.startsWith(PREFIX)) {
			return null;
		}
		return authorizationHeader.substring(PREFIX.length()).trim();
	}
}
