package com.bigboxer23.solar_moon.ingest.sma;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.bigboxer23.solar_moon.IComponentRegistry;
import com.bigboxer23.solar_moon.customer.CustomerComponent;
import com.bigboxer23.solar_moon.data.Customer;
import com.bigboxer23.solar_moon.data.Device;
import com.bigboxer23.solar_moon.data.DeviceData;
import com.bigboxer23.solar_moon.device.DeviceComponent;
import com.bigboxer23.solar_moon.ingest.IngestComponent;
import com.bigboxer23.solar_moon.location.LocationComponent;
import com.bigboxer23.solar_moon.search.OpenSearchComponent;
import java.lang.reflect.Field;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.mockito.ArgumentCaptor;
import org.mockito.junit.jupiter.MockitoExtension;
import org.w3c.dom.Node;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;

@ExtendWith(MockitoExtension.class)
@Execution(ExecutionMode.SAME_THREAD)
@org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
class SMAIngestComponentTest {

	private SMAIngestComponent component;
	private S3Client mockS3Client;
	private DeviceComponent mockDeviceComponent;
	private DeviceComponent originalDeviceComponent;
	private IngestComponent mockGenerationComponent;
	private IngestComponent originalGenerationComponent;
	private LocationComponent mockLocationComponent;
	private LocationComponent originalLocationComponent;
	private CustomerComponent mockCustomerComponent;
	private CustomerComponent originalCustomerComponent;
	private OpenSearchComponent mockOSComponent;
	private OpenSearchComponent originalOSComponent;

	private static final String VALID_SMA_XML = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
			+ "<ClusterController>"
			+ "<CurrentPublic>"
			+ "<Key>123456789:Power</Key>"
			+ "<Timestamp>2025-01-15T10:30:00</Timestamp>"
			+ "<Mean>5000</Mean>"
			+ "</CurrentPublic>"
			+ "<CurrentPublic>"
			+ "<Key>123456789:Total yield</Key>"
			+ "<Timestamp>2025-01-15T10:30:00</Timestamp>"
			+ "<Mean>10000</Mean>"
			+ "</CurrentPublic>"
			+ "<MeanPublic>"
			+ "<Key>123456789:Grid voltage phase L1</Key>"
			+ "<Timestamp>2025-01-15T10:30:00</Timestamp>"
			+ "<Mean>240</Mean>"
			+ "</MeanPublic>"
			+ "</ClusterController>";

	private static final String MULTI_DEVICE_XML = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
			+ "<ClusterController>"
			+ "<CurrentPublic>"
			+ "<Key>Device1:Total yield</Key>"
			+ "<Timestamp>2025-01-15T10:30:00</Timestamp>"
			+ "<Mean>50000</Mean>"
			+ "</CurrentPublic>"
			+ "<CurrentPublic>"
			+ "<Key>Device2:Total yield</Key>"
			+ "<Timestamp>2025-01-15T10:30:00</Timestamp>"
			+ "<Mean>20000</Mean>"
			+ "</CurrentPublic>"
			+ "</ClusterController>";

	@BeforeEach
	void setUp() throws Exception {
		originalDeviceComponent = IComponentRegistry.deviceComponent;
		originalGenerationComponent = IComponentRegistry.generationComponent;
		originalLocationComponent = IComponentRegistry.locationComponent;
		originalCustomerComponent = IComponentRegistry.customerComponent;
		originalOSComponent = IComponentRegistry.OSComponent;

		mockS3Client = mock(S3Client.class);
		mockDeviceComponent = mock(DeviceComponent.class);
		mockGenerationComponent = mock(IngestComponent.class);
		mockLocationComponent = mock(LocationComponent.class);
		mockCustomerComponent = mock(CustomerComponent.class);
		mockOSComponent = mock(OpenSearchComponent.class);

		setFinalStatic(IComponentRegistry.class.getField("deviceComponent"), mockDeviceComponent);
		setFinalStatic(IComponentRegistry.class.getField("generationComponent"), mockGenerationComponent);
		setFinalStatic(IComponentRegistry.class.getField("locationComponent"), mockLocationComponent);
		setFinalStatic(IComponentRegistry.class.getField("customerComponent"), mockCustomerComponent);
		setFinalStatic(IComponentRegistry.class.getField("OSComponent"), mockOSComponent);

		when(mockLocationComponent.getLocalTimeZone(anyDouble(), anyDouble()))
				.thenReturn(Optional.of("America/New_York"));
		Customer mockCustomer = new Customer();
		mockCustomer.setDefaultTimezone("America/New_York");
		when(mockCustomerComponent.findCustomerByCustomerId(anyString())).thenReturn(Optional.of(mockCustomer));

		when(IComponentRegistry.generationComponent.findDeviceFromDeviceNameFuzzy(anyString(), anyString()))
				.thenAnswer(invocation -> {
					String deviceName = invocation.getArgument(1, String.class);
					Device device = new Device();
					device.setId("device-" + deviceName);
					device.setClientId("customer-1");
					device.setDeviceName(deviceName);
					device.setSiteId("site-1");
					device.setSite("Test Site");
					return device;
				});
		when(IComponentRegistry.generationComponent.handleDevice(any(Device.class), any(DeviceData.class)))
				.thenAnswer(invocation -> {
					DeviceData deviceData = new DeviceData();
					deviceData.setDeviceId("device-1");
					deviceData.setCustomerId("customer-1");
					deviceData.setSiteId("site-1");
					deviceData.setDate(new Date());
					return deviceData;
				});

		component = new SMAIngestComponent() {
			@Override
			public S3Client getS3Client() {
				return mockS3Client;
			}
		};
	}

	@AfterEach
	void tearDown() throws Exception {
		setFinalStatic(IComponentRegistry.class.getField("deviceComponent"), originalDeviceComponent);
		setFinalStatic(IComponentRegistry.class.getField("generationComponent"), originalGenerationComponent);
		setFinalStatic(IComponentRegistry.class.getField("locationComponent"), originalLocationComponent);
		setFinalStatic(IComponentRegistry.class.getField("customerComponent"), originalCustomerComponent);
		setFinalStatic(IComponentRegistry.class.getField("OSComponent"), originalOSComponent);
	}

	private void setFinalStatic(Field field, Object newValue) throws Exception {
		field.setAccessible(true);

		java.lang.reflect.Field unsafeField = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
		unsafeField.setAccessible(true);
		sun.misc.Unsafe unsafe = (sun.misc.Unsafe) unsafeField.get(null);

		Object staticFieldBase = unsafe.staticFieldBase(field);
		long staticFieldOffset = unsafe.staticFieldOffset(field);
		unsafe.putObject(staticFieldBase, staticFieldOffset, newValue);
	}

	@Test
	void testMockSetup() {
		assertEquals(IComponentRegistry.generationComponent, mockGenerationComponent);
		Device result =
				IComponentRegistry.generationComponent.findDeviceFromDeviceNameFuzzy("customer-1", "TestDevice");
		assertNotNull(result);
		assertEquals("TestDevice", result.getDeviceName());
	}

	@Test
	void testIngestXMLFile_nullXml() throws Exception {
		component.ingestXMLFile(null, "customer-1");

		verify(mockGenerationComponent, never()).handleDevice(any(), any());
	}

	@Test
	void testIngestXMLFile_emptyXml() throws Exception {
		component.ingestXMLFile("", "customer-1");

		verify(mockGenerationComponent, never()).handleDevice(any(), any());
	}

	@Test
	void testIngestXMLFile_nullCustomerId() throws Exception {
		component.ingestXMLFile(VALID_SMA_XML, null);

		verify(mockGenerationComponent, never()).handleDevice(any(), any());
	}

	@Test
	void testIngestXMLFile_emptyCustomerId() throws Exception {
		component.ingestXMLFile(VALID_SMA_XML, "");

		verify(mockGenerationComponent, never()).handleDevice(any(), any());
	}

	@Test
	void testIngestXMLFile_validXml() throws Exception {
		component.ingestXMLFile(VALID_SMA_XML, "customer-1");

		verify(mockGenerationComponent, atLeastOnce()).handleDevice(any(Device.class), any(DeviceData.class));
	}

	@Test
	void testProcessChildNode_validNode() throws Exception {
		String xml = "<Device>"
				+ "<Key>123456789:Power</Key>"
				+ "<Timestamp>2025-01-15T10:30:00</Timestamp>"
				+ "<Mean>5000</Mean>"
				+ "</Device>";

		Node node = javax.xml.parsers.DocumentBuilderFactory.newInstance()
				.newDocumentBuilder()
				.parse(new org.xml.sax.InputSource(new java.io.StringReader(xml)))
				.getDocumentElement();

		SMARecord record = component.processChildNode(node);

		assertNotNull(record);
		assertEquals("123456789", record.getDevice());
		assertEquals("Power", record.getAttributeName());
		assertEquals("2025-01-15T10:30:00", record.getTimestamp());
		assertEquals("5000", record.getValue());
	}

	@Test
	void testProcessChildNode_tenDigitSerial() throws Exception {
		SMARecord record = component.processChildNode(parseNode("<Device><Key>SN: 3023468998 (SN: 3023468998 -"
				+ " 3.04):3023468998:Power</Key><Mean>17442</Mean></Device>"));

		assertEquals("3023468998", record.getDevice());
		assertEquals("Power", record.getAttributeName());
		assertEquals("17442", record.getValue());
	}

	@Test
	void testProcessChildNode_nineDigitSerialWithLabel() throws Exception {
		SMARecord record =
				component.processChildNode(parseNode("<Device><Key>SN: 191210245 (SN: 191210245 - 1.03):191210245:Total"
						+ " yield</Key><Mean>241203.1</Mean></Device>"));

		assertEquals("191210245", record.getDevice());
		assertEquals("Total yield", record.getAttributeName());
	}

	@Test
	void testProcessChildNode_mismatchedSerialInLabelUsesFirstSerial() throws Exception {
		SMARecord record = component.processChildNode(parseNode("<Device><Key>SN: 191260183 (SN: 900001347 -"
				+ " 1.05):191260183:Power</Key><Mean>17550</Mean></Device>"));

		assertEquals("191260183", record.getDevice());
		assertEquals("Power", record.getAttributeName());
	}

	@Test
	void testProcessChildNode_clusterControllerSerial() throws Exception {
		SMARecord record = component.processChildNode(
				parseNode("<Device><Key>Cluster Controller:165012188:Power</Key>" + "<Mean>697133</Mean></Device>"));

		assertEquals("165012188", record.getDevice());
		assertEquals("Power", record.getAttributeName());
	}

	@Test
	void testProcessChildNode_elevenDigitNumberFallsBackToKeyPrefix() throws Exception {
		SMARecord record = component.processChildNode(
				parseNode("<Device><Key>Meter" + " 12345678901:Power</Key><Mean>5000</Mean></Device>"));

		assertEquals("Meter 12345678901", record.getDevice());
		assertEquals("Power", record.getAttributeName());
	}

	@Test
	void testIngestXMLFile_tenDigitSerialLooksUpBareSerial() throws Exception {
		String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
				+ "<ClusterController>"
				+ "<MeanPublic>"
				+ "<Key>SN: 3023468998 (SN: 3023468998 - 3.04):3023468998:Power</Key>"
				+ "<Timestamp>2026-09-27T12:30:00</Timestamp>"
				+ "<Mean>17442</Mean>"
				+ "</MeanPublic>"
				+ "</ClusterController>";

		component.ingestXMLFile(xml, "customer-1");

		verify(mockGenerationComponent).findDeviceFromDeviceNameFuzzy("customer-1", "3023468998");
		verify(mockGenerationComponent, never())
				.findDeviceFromDeviceNameFuzzy("customer-1", "SN: 3023468998 (SN: 3023468998 - 3.04):3023468998");
	}

	private Node parseNode(String xml) throws Exception {
		return javax.xml.parsers.DocumentBuilderFactory.newInstance()
				.newDocumentBuilder()
				.parse(new org.xml.sax.InputSource(new java.io.StringReader(xml)))
				.getDocumentElement();
	}

	@Test
	void testProcessChildNode_deviceNameWithColon() throws Exception {
		String xml = "<Device>"
				+ "<Key>Device:Name:With:Colons:Power</Key>"
				+ "<Timestamp>2025-01-15T10:30:00</Timestamp>"
				+ "<Mean>5000</Mean>"
				+ "</Device>";

		Node node = javax.xml.parsers.DocumentBuilderFactory.newInstance()
				.newDocumentBuilder()
				.parse(new org.xml.sax.InputSource(new java.io.StringReader(xml)))
				.getDocumentElement();

		SMARecord record = component.processChildNode(node);

		assertNotNull(record);
		assertEquals("Device:Name:With:Colons", record.getDevice());
		assertEquals("Power", record.getAttributeName());
	}

	@Test
	void testGetDateFromSMAS3Path_validPath() {
		Optional<Date> result = component.getDateFromSMAS3Path("customer-id/20250115/file.xml");

		assertTrue(result.isPresent());
		SimpleDateFormat sdf = new SimpleDateFormat("yyyyMMdd");
		assertEquals("20250115", sdf.format(result.get()));
	}

	@Test
	void testGetDateFromSMAS3Path_pathWithTrailingSlash() {
		Optional<Date> result = component.getDateFromSMAS3Path("customer-id/20250115/");

		assertTrue(result.isPresent());
		SimpleDateFormat sdf = new SimpleDateFormat("yyyyMMdd");
		assertEquals("20250115", sdf.format(result.get()));
	}

	@Test
	void testGetDateFromSMAS3Path_nullPath() {
		Optional<Date> result = component.getDateFromSMAS3Path(null);

		assertTrue(result.isEmpty());
	}

	@Test
	void testGetDateFromSMAS3Path_emptyPath() {
		Optional<Date> result = component.getDateFromSMAS3Path("");

		assertTrue(result.isEmpty());
	}

	@Test
	void testGetDateFromSMAS3Path_invalidDateFormat() {
		Optional<Date> result = component.getDateFromSMAS3Path("customer-id/invalid-date/file.xml");

		assertTrue(result.isEmpty());
	}

	@Test
	void testGetDateFromSMAS3Path_impossibleDate() {
		assertTrue(
				component.getDateFromSMAS3Path("customer-id/20251345/file.zip").isEmpty());
	}

	@Test
	void testGetDateFromSMAS3Path_concurrentParsingReturnsCorrectDates() throws Exception {
		ExecutorService executor = Executors.newFixedThreadPool(25);
		try {
			List<Future<Boolean>> results = new ArrayList<>();
			for (int i = 0; i < 2000; i++) {
				String folder = String.format("202608%02d", (i % 28) + 1);
				results.add(executor.submit(() -> component
						.getDateFromSMAS3Path("key/XML/2026/08/" + folder + "/120000.zip")
						.map(date ->
								new SimpleDateFormat("yyyyMMdd").format(date).equals(folder))
						.orElse(false)));
			}
			for (Future<Boolean> result : results) {
				assertTrue(result.get());
			}
		} finally {
			executor.shutdownNow();
		}
	}

	@Test
	void testHandleAccessKeyChange_createNewFolder() {
		when(mockS3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
				.thenReturn(PutObjectResponse.builder().build());

		component.handleAccessKeyChange("", "newAccessKey");

		ArgumentCaptor<PutObjectRequest> captor = ArgumentCaptor.forClass(PutObjectRequest.class);
		verify(mockS3Client).putObject(captor.capture(), any(RequestBody.class));

		assertEquals("newAccessKey/", captor.getValue().key());
	}

	@Test
	void testHandleAccessKeyChange_deleteFolder() {
		when(mockS3Client.deleteObject(any(DeleteObjectRequest.class)))
				.thenReturn(DeleteObjectResponse.builder().build());

		component.handleAccessKeyChange("oldAccessKey", "");

		ArgumentCaptor<DeleteObjectRequest> captor = ArgumentCaptor.forClass(DeleteObjectRequest.class);
		verify(mockS3Client).deleteObject(captor.capture());

		assertEquals("oldAccessKey/", captor.getValue().key());
	}

	@Test
	void testHandleAccessKeyChange_bothEmpty() {
		when(mockS3Client.deleteObject(any(DeleteObjectRequest.class)))
				.thenReturn(DeleteObjectResponse.builder().build());

		component.handleAccessKeyChange("", "");

		verify(mockS3Client, never()).putObject(any(PutObjectRequest.class), any(RequestBody.class));
		verify(mockS3Client).deleteObject(any(DeleteObjectRequest.class));
	}

	@Test
	void testGetDateFormatter_withDeviceTimezone() {
		Device device = createTestDevice();
		device.setLatitude(40.7128);
		device.setLongitude(-74.0060);

		SimpleDateFormat result = SMAIngestComponent.getDateFormatter(device);

		assertNotNull(result);
	}

	@Test
	void testIngestXMLFile_maybeAssignSite() throws Exception {
		Device device1 = createTestDevice();
		device1.setId("device-1");
		device1.setDeviceName("Device1");
		device1.setSiteId(DeviceComponent.NO_SITE);

		Device device2 = createTestDevice();
		device2.setId("device-2");
		device2.setDeviceName("Device2");
		device2.setSiteId(DeviceComponent.NO_SITE);

		Device siteDevice = createTestDevice();
		siteDevice.setId("site-1");
		siteDevice.setDeviceName("Device1");
		siteDevice.setSiteId("site-1");

		when(mockGenerationComponent.findDeviceFromDeviceNameFuzzy(eq("customer-1"), anyString()))
				.thenAnswer(invocation -> {
					String deviceName = invocation.getArgument(1, String.class);
					Device unassigned = new Device();
					unassigned.setId("device-" + deviceName);
					unassigned.setClientId("customer-1");
					unassigned.setDeviceName(deviceName);
					unassigned.setSiteId(DeviceComponent.NO_SITE);
					unassigned.setSite(DeviceComponent.NO_SITE);
					return unassigned;
				});
		when(mockDeviceComponent.findDeviceByDeviceName("customer-1", "Device1"))
				.thenReturn(Optional.of(siteDevice));
		when(mockDeviceComponent.updateDevice(any(Device.class))).thenReturn(Optional.of(siteDevice));

		component.ingestXMLFile(MULTI_DEVICE_XML, "customer-1");

		verify(mockDeviceComponent, atLeastOnce()).findDeviceByDeviceName(eq("customer-1"), anyString());
	}

	@Test
	void testIngestXMLFile_checkForNewDevicesAndAssignSite() throws Exception {
		Device device1 = createTestDevice();
		device1.setId("device-1");
		device1.setDeviceName("123456789");
		device1.setSiteId("site-1");
		device1.setSite("Site 1");

		component.ingestXMLFile(VALID_SMA_XML, "customer-1");

		verify(mockGenerationComponent, atLeastOnce()).handleDevice(any(Device.class), any(DeviceData.class));
	}

	@Test
	void testIngestXMLFile_addMissingDevices() throws Exception {
		Device device1 = createTestDevice();
		device1.setId("device-1");
		device1.setDeviceName("123456789");
		device1.setSiteId("site-1");
		device1.setSite("Site 1");
		device1.setLatitude(40.7128);
		device1.setLongitude(-74.0060);

		Device ghostDevice = createTestDevice();
		ghostDevice.setId("ghost-1");
		ghostDevice.setDeviceName("GhostDevice");
		ghostDevice.setSiteId("site-1");
		ghostDevice.setDisabled(false);

		when(mockDeviceComponent.getDevicesBySiteId("customer-1", "site-1")).thenReturn(List.of(device1, ghostDevice));
		when(mockLocationComponent.isDay(any(Date.class), anyDouble(), anyDouble()))
				.thenReturn(Optional.of(true));

		component.ingestXMLFile(VALID_SMA_XML, "customer-1");

		verify(mockDeviceComponent).getDevicesBySiteId("customer-1", "site-1");
		verify(mockGenerationComponent, atLeast(2)).handleDevice(any(), any());
	}

	@Test
	void testIngestXMLFile_skipsDisabledGhostDevices() throws Exception {
		Device device1 = createTestDevice();
		device1.setId("device-1");
		device1.setDeviceName("123456789");
		device1.setSiteId("site-1");
		device1.setSite("Site 1");
		device1.setLatitude(40.7128);
		device1.setLongitude(-74.0060);

		Device disabledDevice = createTestDevice();
		disabledDevice.setId("disabled-1");
		disabledDevice.setDeviceName("DisabledDevice");
		disabledDevice.setSiteId("site-1");
		disabledDevice.setDisabled(true);

		when(mockDeviceComponent.getDevicesBySiteId("customer-1", "site-1"))
				.thenReturn(List.of(device1, disabledDevice));
		when(mockLocationComponent.isDay(any(Date.class), anyDouble(), anyDouble()))
				.thenReturn(Optional.of(true));

		component.ingestXMLFile(VALID_SMA_XML, "customer-1");

		verify(mockGenerationComponent, times(1)).handleDevice(any(), any());
	}

	@Test
	void testIngestXMLFile_backfillsTotalEnergyWhenZero() throws Exception {
		String zeroYieldXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
				+ "<ClusterController>"
				+ "<CurrentPublic>"
				+ "<Key>123456789:Total yield</Key>"
				+ "<Timestamp>2025-01-15T10:30:00</Timestamp>"
				+ "<Mean>0</Mean>"
				+ "</CurrentPublic>"
				+ "</ClusterController>";

		when(mockOSComponent.getMaxTotalEnergyConsumed(anyString(), anyString(), anyLong()))
				.thenReturn(500f);

		component.ingestXMLFile(zeroYieldXml, "customer-1");

		ArgumentCaptor<DeviceData> captor = ArgumentCaptor.forClass(DeviceData.class);
		verify(mockGenerationComponent).handleDevice(any(), captor.capture());

		assertEquals(500f, captor.getValue().getTotalEnergyConsumed());
	}

	@Test
	void testIngestXMLFile_convertsPowerToKw() throws Exception {
		component.ingestXMLFile(VALID_SMA_XML, "customer-1");

		ArgumentCaptor<DeviceData> captor = ArgumentCaptor.forClass(DeviceData.class);
		verify(mockGenerationComponent).handleDevice(any(), captor.capture());

		assertEquals(5.0f, captor.getValue().getTotalRealPower());
	}

	@Test
	void testIngestXMLFile_whenDeviceCannotBeCreated_skipsDeviceWithoutFailingFile() throws Exception {
		when(mockGenerationComponent.findDeviceFromDeviceNameFuzzy(anyString(), anyString()))
				.thenReturn(null);

		component.ingestXMLFile(MULTI_DEVICE_XML, "customer-1");

		verify(mockGenerationComponent, never()).handleDevice(any(Device.class), any(DeviceData.class));
	}

	@Test
	void testIngestXMLFile_whenOneDeviceCannotBeCreated_stillIngestsTheOthers() throws Exception {
		when(mockGenerationComponent.findDeviceFromDeviceNameFuzzy(eq("customer-1"), anyString()))
				.thenAnswer(invocation -> {
					String deviceName = invocation.getArgument(1, String.class);
					if ("Device2".equals(deviceName)) {
						return null;
					}
					Device device = new Device();
					device.setId("device-" + deviceName);
					device.setClientId("customer-1");
					device.setDeviceName(deviceName);
					device.setSiteId("site-1");
					device.setSite("Test Site");
					return device;
				});

		component.ingestXMLFile(MULTI_DEVICE_XML, "customer-1");

		verify(mockGenerationComponent, times(1)).handleDevice(any(Device.class), any(DeviceData.class));
	}

	@Test
	void testIngestXMLFile_assignsUnassignedDeviceToSiteOfItsPeers() throws Exception {
		when(mockGenerationComponent.findDeviceFromDeviceNameFuzzy(eq("customer-1"), anyString()))
				.thenAnswer(invocation -> {
					String deviceName = invocation.getArgument(1, String.class);
					Device device = new Device();
					device.setId("device-" + deviceName);
					device.setClientId("customer-1");
					device.setDeviceName(deviceName);
					if ("Device2".equals(deviceName)) {
						device.setSiteId(DeviceComponent.NO_SITE);
						device.setSite(DeviceComponent.NO_SITE);
					} else {
						device.setSiteId("site-1");
						device.setSite("Test Site");
					}
					return device;
				});
		when(mockDeviceComponent.getDevicesBySiteId("customer-1", "site-1")).thenReturn(List.of());

		component.ingestXMLFile(MULTI_DEVICE_XML, "customer-1");

		ArgumentCaptor<Device> captor = ArgumentCaptor.forClass(Device.class);
		verify(mockDeviceComponent, atLeastOnce()).updateDevice(captor.capture());
		Device reassigned = captor.getAllValues().stream()
				.filter(d -> "device-Device2".equals(d.getId()))
				.findFirst()
				.orElseThrow();
		assertEquals("site-1", reassigned.getSiteId());
		assertEquals("Test Site", reassigned.getSite());
	}

	@Test
	void testIngestXMLFile_withNullSiteOnDevice_doesNotFail() throws Exception {
		when(mockGenerationComponent.findDeviceFromDeviceNameFuzzy(eq("customer-1"), anyString()))
				.thenAnswer(invocation -> {
					String deviceName = invocation.getArgument(1, String.class);
					Device device = new Device();
					device.setId("device-" + deviceName);
					device.setClientId("customer-1");
					device.setDeviceName(deviceName);
					device.setSiteId("site-1");
					device.setSite(null);
					return device;
				});

		component.ingestXMLFile(MULTI_DEVICE_XML, "customer-1");

		verify(mockGenerationComponent, atLeastOnce()).handleDevice(any(Device.class), any(DeviceData.class));
	}

	private Device createTestDevice() {
		Device device = new Device();
		device.setId("device-1");
		device.setClientId("customer-1");
		device.setDeviceName("TestDevice");
		device.setSiteId("site-1");
		device.setSite("Test Site");
		return device;
	}

	private DeviceData createTestDeviceData() {
		DeviceData deviceData = new DeviceData();
		deviceData.setDeviceId("device-1");
		deviceData.setCustomerId("customer-1");
		deviceData.setSiteId("site-1");
		deviceData.setDate(new Date());
		return deviceData;
	}
}
