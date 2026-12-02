package com.bigboxer23.solar_moon.ingest;

import com.bigboxer23.solar_moon.IComponentRegistry;
import com.bigboxer23.solar_moon.data.Device;
import com.bigboxer23.solar_moon.data.DeviceData;
import com.bigboxer23.solar_moon.util.TokenGenerator;
import com.bigboxer23.solar_moon.web.TransactionUtil;
import java.util.*;
import lombok.extern.slf4j.Slf4j;
import org.opensearch.client.ResponseException;
import software.amazon.awssdk.utils.StringUtils;

/** Class to read data from the generation meter web interface */
// @Component
@Slf4j
public class IngestComponent implements MeterConstants {
	public DeviceData handleDevice(Device device, DeviceData deviceData) throws ResponseException {
		if (deviceData == null) {
			log.info("deviceData was not valid, not handling.");
			return null;
		}
		if (device == null) {
			log.info("device was not valid, not handling.");
			return null;
		}

		Optional<Device> site =
				IComponentRegistry.deviceComponent.findDeviceById(device.getSiteId(), device.getClientId());
		if (device.isDeviceSite()) {
			deviceData.setSite(true);
		}
		calculateTotalEnergyConsumed(deviceData);
		IComponentRegistry.locationComponent.addLocationData(deviceData, site.orElse(null));
		IComponentRegistry.weatherComponent.addWeatherData(deviceData, site.orElse(null));
		IComponentRegistry.alarmComponent.resolveActiveAlarms(deviceData);
		IComponentRegistry.linkedDeviceComponent.addLinkedDeviceData(device, deviceData);
		IComponentRegistry.OSComponent.logData(
				deviceData.getDate() != null ? deviceData.getDate() : new Date(),
				Collections.singletonList(deviceData));

		IComponentRegistry.virtualDeviceComponent.handleVirtualDevice(deviceData);
		return deviceData;
	}

	/**
	 * Calculate the difference of power consumed since the last run. Add a new field with the
	 * difference
	 */
	private void calculateTotalEnergyConsumed(DeviceData deviceData) {
		if (deviceData.getDeviceId() == null) {
			log.info("Can't calc total energy w/o device id");
			return;
		}
		log.debug("calculating total energy consumed. " + deviceData.getDeviceId());
		float totalEnergyConsumption = deviceData.getTotalEnergyConsumed();
		if (totalEnergyConsumption < 0) {
			return;
		}
		deviceData.setEnergyConsumed(
				Optional.ofNullable(IComponentRegistry.OSComponent.getTotalEnergyConsumed(deviceData.getDeviceId()))
						.map(previousTotalEnergyConsumed -> zeroObviouslyBadValues(
								maybeCorrectForRollover(previousTotalEnergyConsumed, totalEnergyConsumption)
										- previousTotalEnergyConsumed))
						.orElse(0f));
	}

	private float zeroObviouslyBadValues(float energyConsumed) {
		float returnValue = energyConsumed < 0 || energyConsumed > 1000 ? 0 : energyConsumed;
		if (returnValue != energyConsumed) {
			log.warn("incorrect energy consumed value seen " + energyConsumed);
		}
		return returnValue;
	}

	/**
	 * Obvius device has rollover at 10Gwh, add a correction when determining Wh calculation
	 *
	 * @param prev
	 * @param newTotal
	 * @return
	 */
	protected float maybeCorrectForRollover(float prev, float newTotal) {
		if (prev < newTotal) {
			return newTotal;
		}
		if (newTotal < OBVIOUS_ROLLOVER_MARGIN
				&& prev > (OBVIOUS_ROLLOVER - OBVIOUS_ROLLOVER_MARGIN)
				&& prev < OBVIOUS_ROLLOVER) {
			return OBVIOUS_ROLLOVER + newTotal;
		}
		return newTotal;
	}

	/**
	 * Concurrent ingests of the same new device all derive the same id, so the conditional put in
	 * the repository lets exactly one create it. Losers (and callers whose device-name lookup
	 * missed an existing device due to GSI lag) re-read the winner by id.
	 */
	private Device addDevice(String customerId, String deviceName) {
		log.warn("New device found, " + deviceName);
		String id = getDeterministicDeviceId(customerId, deviceName);
		Device device = IComponentRegistry.deviceComponent.addDevice(new Device(id, customerId, deviceName));
		if (device != null) {
			return device;
		}
		return IComponentRegistry.deviceComponent
				.findDeviceByIdConsistent(id, customerId)
				.orElse(null);
	}

	public static String getDeterministicDeviceId(String customerId, String deviceName) {
		return TokenGenerator.generateDeterministicToken(customerId + ":" + deviceName);
	}

	public Device findDeviceFromDeviceName(String customerId, String deviceName) {
		return findDeviceFromDeviceName(customerId, deviceName, false);
	}

	public Device findDeviceFromDeviceNameFuzzy(String customerId, String deviceName) {
		return findDeviceFromDeviceName(customerId, deviceName, true);
	}

	private Device findDeviceFromDeviceName(String customerId, String deviceName, boolean fuzzy) {
		if (StringUtils.isEmpty(customerId) || StringUtils.isEmpty(deviceName)) {
			log.warn("customer id or device name is null, can't find");
			return null;
		}
		log.debug("finding device from device name/customer id " + deviceName + " " + customerId);
		Optional<Device> exactMatch = IComponentRegistry.deviceComponent.findDeviceByDeviceName(customerId, deviceName);

		Device device = exactMatch
				.or(() -> {
					if (fuzzy) {
						log.debug("Exact match not found, trying fuzzy match for " + deviceName);
						Optional<Device> fuzzyMatch =
								IComponentRegistry.deviceComponent.getDevicesForCustomerId(customerId).stream()
										.filter(d -> !d.isDisabled())
										.filter(d -> d.getDeviceName() != null
												&& d.getDeviceName().contains(deviceName))
										.findFirst();
						if (fuzzyMatch.isPresent()) {
							log.error("Fuzzy match found, updating device name from "
									+ fuzzyMatch.get().getDeviceName()
									+ " to "
									+ deviceName);
							Device updatedDevice = fuzzyMatch.get();
							updatedDevice.setDeviceName(deviceName);
							IComponentRegistry.deviceComponent.updateDevice(updatedDevice);
							return fuzzyMatch;
						}
					}
					return Optional.empty();
				})
				.orElseGet(() -> addDevice(customerId, deviceName));
		if (device != null) {
			TransactionUtil.addDeviceId(device.getId(), device.getSiteId());
		}
		return device;
	}
}
