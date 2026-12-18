find_package(Qt6 REQUIRED COMPONENTS Core DBus Qml)
find_package(OpenSSL REQUIRED COMPONENTS Crypto)

add_library(${CMAKE_PROJECT_NAME}
	main.cpp
	nfcbackend.cpp
	nfccrypto.cpp
	ndefcodec.cpp
	type4tag.cpp
)

asteroid_app_qml_module(${CMAKE_PROJECT_NAME}
	main.qml
)

# NfcBackend uses Q_OBJECT; make sure moc runs even if the Asteroid
# CMake settings ever stop enabling AUTOMOC globally.
set_target_properties(${CMAKE_PROJECT_NAME} PROPERTIES AUTOMOC ON)

target_link_libraries(
	${CMAKE_PROJECT_NAME}
	PUBLIC
		Asteroid::AsteroidApp6
		Qt6::Core
		Qt6::DBus
		Qt6::Qml
		OpenSSL::Crypto
)

install(
	TARGETS ${CMAKE_PROJECT_NAME}
	DESTINATION ${CMAKE_INSTALL_LIBDIR}
)
