package web

// TLSStatus is read atomically when HTTPS is started/retried through the admin UI.
func (s *Server) TLSStatus() (int, string, string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.TLSPort, s.TLSPin, s.tlsStartupError
}
func (s *Server) SetTLSStatus(port int, pin, problem string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.TLSPort = port
	s.TLSPin = pin
	s.tlsStartupError = problem
}
