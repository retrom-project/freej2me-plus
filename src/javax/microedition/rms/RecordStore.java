/*
	This file is part of FreeJ2ME.

	FreeJ2ME is free software: you can redistribute it and/or modify
	it under the terms of the GNU General Public License as published by
	the Free Software Foundation, either version 3 of the License, or
	(at your option) any later version.

	FreeJ2ME is distributed in the hope that it will be useful,
	but WITHOUT ANY WARRANTY; without even the implied warranty of
	MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
	GNU General Public License for more details.

	You should have received a copy of the GNU General Public License
	along with FreeJ2ME.  If not, see http://www.gnu.org/licenses/
*/
package javax.microedition.rms;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Scanner;
import java.util.Vector;

import org.recompile.mobile.Base64Util;
import org.recompile.mobile.Mobile;
import org.recompile.mobile.MobilePlatform;

public class RecordStore
{

	public static final int AUTHMODE_APPLEVEL = 2; // This probably won't ever be used, but since RecordStore now has quite a few bits from MIDP 3.0, having this defined wouldn't hurt
	public static final int AUTHMODE_ANY = 1;
	public static final int AUTHMODE_PRIVATE = 0;

	protected RecordStore thisStore;

	private final String RMS_VERSION = "1.0.0";

	private String name;

	private String basename, suitename, vendorname, password;
	private boolean writable, writablebyothers;
	private int authmode;

	private String rmsPath;

	private String rmsFile;
    private RecordStoreStorage storage;

	private File file;

	private int version = 0;

	private int nextid = 1;

	private Vector<byte[]> records; // Records contains the actual record data (on DoJa, this saves the scratchPad data for the given index)
	private Vector<Integer> recordIds; // recordIds contains the id of the record data in the respective "records" position (recordIds[4] = recordId value of records[4] which is != its actual position in the vector)
	private Vector<Integer> recordTags; // recordTags contains the tags tied to each position of recordIDs

	private int scratchPadIndex = 0; // DoJa-only, used to differentiate between multiple scratchpads when writing

	private Vector<RecordListener> listeners;
	private static final Map<String, RecordStore> openedStores = new HashMap<String, RecordStore>();
	private String storeKey;

	private long lastModified = 0;

	private int recordsOpened = 0;

	protected boolean recordStoreIsOpen = false;

	private RecordStore(String recordStoreName, boolean createIfNecessary, String vendorname, String suitename, int authmode, boolean writable, String password) throws RecordStoreException, RecordStoreNotFoundException, SecurityException
	{
		if(recordStoreName == null) { throw new NullPointerException("RecordStore received a null argument"); }

		basename = generateBaseName(vendorname, recordStoreName);

		Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "> RecordStore "+basename);

		records = new Vector<byte[]>();
		recordIds = new Vector<Integer>();
		recordTags = new Vector<Integer>();
		listeners = new Vector<RecordListener>();

		records.add(new byte[]{}); // dummy record (record ids start at 1)
		recordIds.add(0);
		recordTags.add(0);

		name = recordStoreName;

		if(name == "") { throw(new RecordStoreException("The record name:'"+ name +"' is not valid")); }

		this.password = password; // We don't really encrypt anything, so password is worthless at the moment
		this.writable = writable;
		this.writablebyothers = (writable && authmode == AUTHMODE_ANY); // Sets if this record can be written to by other suites
		this.authmode = authmode;
		this.vendorname = vendorname;
		this.suitename = suitename;

		rmsPath = storePath(suitename);
		rmsFile = new File(rmsPath, basename + ".rms").getPath();

		// Check if the record directory exists, if not, create it.
		try
		{
			File rmsDir = new File(rmsPath);
			if (!rmsDir.exists()) { rmsDir.mkdirs(); }
		}
		catch (Exception e)
		{
			Mobile.log(Mobile.LOG_ERROR, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + e.getMessage());
			throw(new RecordStoreException("Problem Creating Record Store Path "+rmsPath));
		}

        storage = new RecordStoreStorage(new File(rmsPath), basename);
        try { storage.recover(); }
        catch (IOException failure) { throw new RecordStoreException("Cannot recover RMS: " + failure); }

		// Load actual record data
		file = new File(rmsFile);

		if(!file.exists())
		{
			Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": New recordStore file format not found, checking for legacy one...");
			file = new File(rmsPath+"/"+name);
			if(!file.exists())
			{
				Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": Legacy recordStore file not found either, will create if necessary...");
				loadRecordStore(createIfNecessary);
			}
			else
			{
				Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": Legacy recordStore file found! Converting to new format...");
				loadLegacyRecordStore(rmsPath+"/"+name, createIfNecessary);
			}

		}
		else { loadRecordStore(createIfNecessary); }

		storage.remember(recordSnapshot());
		recordStoreIsOpen = true;
		recordsOpened = 1;

		thisStore = this;
	}

	// We don't add anything to recordIds here, as all this does is load records when a recordStore is opened (recordIds are loaded right after lastModified)
	private void loadRecord(byte[] data, int offset, int numBytes)
	{
		Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "loading Record...");
		byte[] rec = Arrays.copyOfRange(data, offset, offset+numBytes);
		if(rec==null) { rec = new byte[]{}; }
		records.addElement(rec);
	}

	private int getUInt16(byte[] data, int offset)
	{
		int out = 0;

		out |= (((int)data[offset])   & 0xFF) << 8;
		out |= (((int)data[offset+1]) & 0xFF);

		return out;
	}

	private int getUint32(byte[] data, int offset)
	{
		int out = 0;

		out |= (((int)data[offset])   & 0xFF) << 24;
		out |= (((int)data[offset+1]) & 0xFF) << 16;
		out |= (((int)data[offset+2]) & 0xFF) << 8;
		out |= (((int)data[offset+3]) & 0xFF);

		return out;
	}

	private void setUInt16(byte[] data, int offset, int val)
	{
		data[offset]   = (byte)((val>>8) & 0xFF);
		data[offset+1] = (byte)((val)    & 0xFF);
	}

	private byte[] setUInt32(int offset, int val)
	{
		byte[] data = new byte[4];

		data[offset]   = (byte)((val>>24)  & 0xFF);
		data[offset+1] = (byte)((val>>16)  & 0xFF);
		data[offset+2] = (byte)((val>>8)   & 0xFF);
		data[offset+3] = (byte)((val)      & 0xFF);

		return data;
	}

	private long getLong(byte[] data, int offset)
	{
		long out = 0;

		out |= (((long)data[offset])   & 0xFF) << 56;
		out |= (((long)data[offset+1]) & 0xFF) << 48;
		out |= (((long)data[offset+2]) & 0xFF) << 40;
		out |= (((long)data[offset+3]) & 0xFF) << 32;
		out |= (((long)data[offset+4]) & 0xFF) << 24;
		out |= (((long)data[offset+5]) & 0xFF) << 16;
		out |= (((long)data[offset+6]) & 0xFF) << 8;
		out |= (((long)data[offset+7]) & 0xFF);

		return out;
	}

	private void setLong(byte[] data, int offset, long val)
	{
		data[offset]   = (byte)((val>>56) & 0xFF);
		data[offset+1] = (byte)((val>>48) & 0xFF);
		data[offset+2] = (byte)((val>>40) & 0xFF);
		data[offset+3] = (byte)((val>>32) & 0xFF);
		data[offset+4] = (byte)((val>>24) & 0xFF);
		data[offset+5] = (byte)((val>>16) & 0xFF);
		data[offset+6] = (byte)((val>>8)  & 0xFF);
		data[offset+7] = (byte)((val)     & 0xFF);
	}

	public synchronized int addRecord(byte[] data, int offset, int numBytes) throws RecordStoreException, RecordStoreFullException, SecurityException
	{
		return addRecord(data, offset, numBytes, 0);
	}

	public synchronized int addRecord(byte[] data, int offset, int numBytes, int tag) throws RecordStoreException, RecordStoreFullException, SecurityException
	{
		Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "> Add Record "+nextid+ " to "+name + " with tag " + tag + ", length " + numBytes);

		if(!recordStoreIsOpen) { throw new RecordStoreNotOpenException("Cannot add record, as Record Store is not open"); }
		if(!Mobile.getPlatform().loader.suitename.equals(this.suitename) && !writablebyothers) { throw new SecurityException("This suite does not have write access to this RecordStore"); }
		if (data == null && numBytes > 0) { throw new NullPointerException("Cannot add record, as it is null"); }

		try
		{

			byte[] rec = new byte[]{};

			// Only try to copy data if there's data to begin with, as some apps may try to store a record with zero-length data
			if(data != null && data.length != 0)
			{
				if(offset < 0 || numBytes < 0 || offset + numBytes > data.length) { throw new ArrayIndexOutOfBoundsException("Tried to access invalid record data position"); }
				rec = Arrays.copyOfRange(data, offset, offset+numBytes);
			}

			records.addElement(rec);
			recordIds.addElement(nextid);
			recordTags.addElement(tag); // Tag will be tied to the current ID in recordIDs


			lastModified = System.currentTimeMillis();
			version++;
			nextid++;

			saveRecordStore();

			for(int i=0; i<listeners.size(); i++) { listeners.get(i).recordAdded(this, nextid-1); }
			return nextid-1; // Return the new record's id, not the next one's.
		}
		catch (Exception e) { throw(new RecordStoreException("Can't Add RMS Record: " + e.getMessage())); }
	}

	public synchronized void closeRecordStore() throws RecordStoreNotOpenException
	{
		synchronized (RecordStore.class)
		{
			if (!recordStoreIsOpen) { throw new RecordStoreNotOpenException("Record Store is not open at this time"); }

			Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "> Close Record");
			if (--recordsOpened > 0) { return; }

			Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "> No more stores opened for " + name + ", cleaning up.");

			if (listeners != null) { listeners.removeAllElements(); }

			records.clear();
			recordTags.clear();
			recordIds.clear();

			recordStoreIsOpen = false;
			openedStores.remove(storeKey);
		}
	}

	public synchronized void deleteRecord(int recordId) throws RecordStoreException, SecurityException
	{
		if(!recordStoreIsOpen) { throw new RecordStoreNotOpenException("Cannot add record, as Record Store is not open"); }
		if(!Mobile.getPlatform().loader.suitename.equals(this.suitename) && !writablebyothers) { throw new SecurityException("This suite does not have write access to this RecordStore"); }
		version++;
		Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "> Delete Record " + recordId);
		records.remove(recordIds.indexOf(recordId));
		recordTags.remove(recordIds.indexOf(recordId));
		recordIds.remove(recordIds.indexOf(recordId));
		saveRecordStore();
		for(int i=0; i<listeners.size(); i++)
		{
			listeners.get(i).recordDeleted(this, recordId);
		}
	}

	// This should only delete records that are tied to the current MIDlet suite
	public static synchronized void deleteRecordStore(String recordStoreName) throws RecordStoreException, RecordStoreNotFoundException
	{
		if(openedStores.containsKey(storeKey(recordStoreName, Mobile.getPlatform().loader.vendorname, Mobile.getPlatform().loader.suitename))) { throw new RecordStoreException("Cannot delete an open record store"); }

		try
		{
			Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "Deleting RecordStore "+recordStoreName);
			File folder = new File(storePath(Mobile.getPlatform().loader.suitename));
			String base = generateBaseName(Mobile.getPlatform().loader.vendorname, recordStoreName);
			boolean exists = new RecordStoreStorage(folder, base).deleteAll();
			File legacy = new File(folder, recordStoreName);
			if (legacy.isFile())
			{
				exists = true;
				if (!legacy.delete()) { Mobile.log(Mobile.LOG_ERROR, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": Failed to delete " + legacy.getName()); }
			}

			// Several older MIDlets replace saves by deleting the store before the
			// first write and assume that deleting a missing store is idempotent.
			// Match that widely deployed behavior in the miniJVM/web frontend while
			// retaining the stricter MIDP behavior for the regular frontends.
			if (!exists)
			{
				if (MobilePlatform.isMiniJvm)
				{
					Mobile.log(Mobile.LOG_WARNING, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": RecordStore does not exist: " + recordStoreName);
					return;
				}
				throw new RecordStoreNotFoundException("RecordStore not found: " + recordStoreName);
			}
		}
		catch (Exception e)
		{
			Mobile.log(Mobile.LOG_ERROR, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "Problem deleting RecordStore "+recordStoreName);
			e.printStackTrace();
			throw new RecordStoreNotFoundException("Could not delete the requested RecordStore");
		}
	}

	public RecordEnumeration enumerateRecords(RecordFilter filter, RecordComparator comparator, boolean keepUpdated)
	{
		Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "RecordStore.enumerateRecords");
		return new enumeration(filter, comparator, keepUpdated);
	}

	public RecordEnumeration enumerateRecords(RecordFilter filter, RecordComparator comparator, boolean keepUpdated, int[] tags)
	{
		Mobile.log(Mobile.LOG_WARNING, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "RecordStore.enumerateRecords with tags not implemented. Enumerating without tags...");
		return new enumeration(filter, comparator, keepUpdated);
	}

	public long getLastModified() { return lastModified; }

	public String getName() { return name; }

	public int getNextRecordID()
	{
		Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "> getNextRecordID");
		return nextid;
	}

	// As noted in the RecordStore Constructor, Record IDs start from 1, so the very first position (0) of the record vector is just padding, hence why this returns size-1;
	public int getNumRecords()
	{
		Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "> getNumRecords:" + (records.size()-1));
		return records.size()-1;
	}

	public synchronized byte[] getRecord(int recordId) throws InvalidRecordIDException, RecordStoreNotOpenException, RecordStoreException
	{
		Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "> getRecord("+recordId+")");
		if (!recordStoreIsOpen) { throw new RecordStoreNotOpenException("Cannot get the record of a closed Record Store"); }

		if(recordId <= 0 || !recordIds.contains(recordId)) { throw new InvalidRecordIDException("getRecord: Invalid Record ID: "+recordId); }

		byte[] t = records.get(recordIds.indexOf(recordId));

		return (t == null || t.length == 0) ? null : t.clone();
	}

	public synchronized int getRecord(int recordId, byte[] buffer, int offset) throws InvalidRecordIDException, RecordStoreNotOpenException, RecordStoreException
	{
		Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "> getRecord(" + recordId + ", " + buffer + ", " + offset + ")");
		if (!recordStoreIsOpen) { throw new RecordStoreNotOpenException("Cannot get the record of a closed Record Store"); }
		int index = recordIds.indexOf(recordId);
		if(recordId <= 0 || index <= 0) { throw new InvalidRecordIDException("getRecord: Invalid Record ID: "+recordId); }
		byte[] temp = records.get(index);
		if (temp == null || temp.length == 0) { return 0; }
		if (offset < 0 || temp.length > buffer.length - offset) { throw new ArrayIndexOutOfBoundsException("Record data won't fit on the provided buffer"); }

		System.arraycopy(temp, 0, buffer, offset, temp.length);

		return temp.length;
	}

	public int getTag(int recordId) throws InvalidRecordIDException, RecordStoreNotOpenException
	{
		Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "> getTag("+recordId+")");
		if (!recordStoreIsOpen) { throw new RecordStoreNotOpenException("Cannot get the record of a closed Record Store"); }
		if(!recordIds.contains(recordId)) { throw new InvalidRecordIDException("getRecord: Invalid Record ID: "+recordId); }

		return recordTags.get(recordIds.indexOf(recordId));
	}

	public synchronized int getRecordSize(int recordId) throws InvalidRecordIDException, RecordStoreNotOpenException, RecordStoreException
	{
		Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "> Get Record Size");
		if (!recordStoreIsOpen) { throw new RecordStoreNotOpenException("Cannot get the record's size on a closed Record Store"); }
		if(!recordIds.contains(recordId)) { throw new InvalidRecordIDException("getRecord: Invalid Record ID: "+recordId); }

		return records.get(recordIds.indexOf(recordId)).length;
	}

	public int getSize() throws RecordStoreNotOpenException
	{
		if (!recordStoreIsOpen) { throw new RecordStoreNotOpenException("Cannot get the size of a closed Record Store"); }

		int size = 0;
		for(int i = 1; i < records.size(); i++) {size += records.get(i).length; }

		return size;
	}

	// 16MiB minus whatever size the RecordStore is currently occupying. Whould be more than enough for everything given how limited those devices were.
	public int getSizeAvailable() throws RecordStoreNotOpenException
	{
		if (!recordStoreIsOpen) { throw new RecordStoreNotOpenException("Cannot get the size of a closed Record Store"); }

		int size = 0;
		for(int i = 1; i < records.size(); i++) {size += records.get(i).length; }

		return 16777216 - size;
	}

	public int getVersion() { return version; }

	public static String[] listRecordStores()
	{
		Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "List Record Stores");
		String rmsPath = storePath(Mobile.getPlatform().loader.suitename);

		try
		{
			File folder = new File(rmsPath);
			File[] files = folder.listFiles();

			// Filter for .rms files only, otherwise this will return a longer array than expected since binary data is saved separately with the same name
			if (files != null)
			{
				List<String> outList = new ArrayList<String>();
				for (File file : files)
				{
					if (file.isFile() && file.getName().endsWith(".rms"))
					{
						Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ":   > '" + returnRecordStoreName(rmsPath+"/"+file.toString().substring(rmsPath.length() + 1)) +"'");
						outList.add(returnRecordStoreName(rmsPath+"/"+file.toString().substring(rmsPath.length() + 1)));
					}
				}

				return outList.toArray(new String[0]);
			}
		}
		catch (Exception e) { e.printStackTrace(); }

		return null;
	}

	private static String storePath(String suiteName)
	{
		try
		{
			return new String((Mobile.getPlatform().dataPath + "./rms/" + suiteName).getBytes(System.getProperty("file.encoding")), System.getProperty("file.encoding").equals(Mobile.supportedEncodings[Mobile.ISO_8859_1]) ? "UTF-8" : Mobile.textEncoding);
		}
		catch (UnsupportedEncodingException e) { throw new IllegalArgumentException(e.toString()); }
	}

	private static String storeKey(String name, String vendor, String suite)
	{
		return new File(storePath(suite)).getAbsolutePath() + "\u0000" + vendor + "\u0000" + name;
	}

	// MIDP repeated opens share one live store and require one close per open.
	// Other stores must not keep a closed handle alive or prevent its deletion.
	private static synchronized RecordStore openStore(String name, boolean create, String vendor, String suite, int authmode, boolean writable, String password) throws RecordStoreException
	{
		if (name == null) { throw new NullPointerException("RecordStore received a null argument"); }
		String key = storeKey(name, vendor, suite);
		RecordStore store = openedStores.get(key);
		if (store != null)
		{
			store.recordsOpened++;
			return store;
		}
		store = new RecordStore(name, create, vendor, suite, authmode, writable, password);
		store.storeKey = key;
		openedStores.put(key, store);
		return store;
	}

	public static RecordStore openRecordStore(String recordStoreName, boolean createIfNecessary) throws RecordStoreException, RecordStoreNotFoundException, SecurityException
	{
		Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "Open Record Store A "+ createIfNecessary + ": " + recordStoreName);
		return openStore(recordStoreName, createIfNecessary, Mobile.getPlatform().loader.vendorname, Mobile.getPlatform().loader.suitename, AUTHMODE_PRIVATE, true, "");
	}

	public static RecordStore openRecordStore(String recordStoreName, boolean createIfNecessary, int authmode, boolean writable) throws RecordStoreException, RecordStoreNotFoundException, SecurityException
	{
		Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "Open Record Store B "+ createIfNecessary + ": " + recordStoreName);
		return openStore(recordStoreName, createIfNecessary, Mobile.getPlatform().loader.vendorname, Mobile.getPlatform().loader.suitename, authmode, writable, "");
	}

	public static RecordStore openRecordStore(String recordStoreName, boolean createIfNecessary, int authmode, boolean writable, String password) throws RecordStoreException, RecordStoreNotFoundException, SecurityException
	{
		Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "Open Record Store C + pass,auth "+ createIfNecessary + ": " + recordStoreName);
		return openStore(recordStoreName, createIfNecessary, Mobile.getPlatform().loader.vendorname, Mobile.getPlatform().loader.suitename, authmode, writable, password);
	}

	/*
	 * These can open a record store from another vendor and suite, so default their access modes to PRIVATE and writable to false as these tokens will change in the constructor,
	 * based on the writable and authentication flags that the file was last saved with.
	 */
	public static RecordStore openRecordStore(String recordStoreName, String vendorName, String suiteName) throws RecordStoreException, RecordStoreNotFoundException, SecurityException
	{
		Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "Open Record Store D:" + recordStoreName);
		return openStore(recordStoreName, false, vendorName, suiteName, AUTHMODE_PRIVATE, false, "");
	}

	public static RecordStore openRecordStore(String recordStoreName, String vendorName, String suiteName, String password) throws RecordStoreException, RecordStoreNotFoundException, SecurityException
	{
		Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "Open Record Store E + pass:" + recordStoreName);
		return openStore(recordStoreName, false, vendorName, suiteName, AUTHMODE_PRIVATE, false, password);
	}

	public void addRecordListener(RecordListener listener) { listeners.add(listener); }

	public void removeRecordListener(RecordListener listener) { listeners.remove(listener); }

	public void setMode(int authmode, boolean writable) throws SecurityException
	{
		if(authmode != AUTHMODE_ANY && authmode != AUTHMODE_PRIVATE) { throw new IllegalArgumentException("Invalid authentication mode"); }
		if(!Mobile.getPlatform().loader.suitename.equals(this.suitename)) { throw new SecurityException("Cannot change another suite's recordStore mode"); }
		this.authmode = authmode;
		this.writable = writable;
	}

	public synchronized void setRecord(int recordId, byte[] newData, int offset, int numBytes) throws RecordStoreException, InvalidRecordIDException, SecurityException
	{
		setRecord(recordId, newData, offset, numBytes, 0);
	}

	public synchronized void setRecord(int recordId, byte[] newData, int offset, int numBytes, int tag) throws RecordStoreException, InvalidRecordIDException, SecurityException
	{
		Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "> Set Record "+recordId+" in "+name + " from " + offset + " to " + (offset+numBytes) +  " with tag " + tag);
		if (!recordStoreIsOpen) { throw new RecordStoreNotOpenException("Cannot set record on a closed Record Store"); }
		if(!Mobile.getPlatform().loader.suitename.equals(this.suitename) && !writablebyothers) { throw new SecurityException("This suite does not have write access to this RecordStore"); }

		if(recordId == 0) { recordId++; } // Records should always start at ID 1
		if(!recordIds.contains(recordId)) { throw new InvalidRecordIDException("setRecord: Invalid Record ID: "+recordId); }
		if(offset < 0 || numBytes < 0 || offset + numBytes > newData.length) { throw new ArrayIndexOutOfBoundsException("Tried to access invalid record data position"); }

		try
		{
			byte[] temp = new byte[numBytes];

			System.arraycopy(newData, offset, temp, 0, numBytes);

			records.set(recordIds.indexOf(recordId), temp);
			recordTags.set(recordIds.indexOf(recordId), tag);
		}
		catch (Exception e)
		{
			Mobile.log(Mobile.LOG_ERROR, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "Problem in Set Record");
			e.printStackTrace();
		}
		lastModified = System.currentTimeMillis();
		version++;
		saveRecordStore();
		for(int i=0; i<listeners.size(); i++) { listeners.get(i).recordChanged(this, recordId); }
	}


	/* ************************************************************
				RecordEnumeration implementation
		*********************************************************** */

	// TODO: Implement tag handling for enumeration, although it might not be needed for MIDP up to 3.0
	private class enumeration implements RecordEnumeration
	{
		private int index;
		private int[] elements, tagsToMatch;
		private int count;
		private boolean keepUpdated;
		RecordFilter filter;
		RecordComparator comparator;

		private final RecordListener recordListener = new RecordListener()
		{
			public void recordAdded(RecordStore recordStore, int recordId) { rebuild(); }

			public void recordChanged(RecordStore recordStore, int recordId) { rebuild(); }

			public void recordDeleted(RecordStore recordStore, int recordId) { rebuild(); }

		};

		public enumeration(RecordFilter filter, RecordComparator comparator, boolean keepUpdated)
		{
			this(filter, comparator, keepUpdated, null);
		}

		public enumeration(RecordFilter filter, RecordComparator comparator, boolean keepUpdated, int[] tags)
		{
			this.keepUpdated = keepUpdated;

			this.filter = filter;
			this.comparator = comparator;
			this.filter = filter;
			this.tagsToMatch = tags;

			rebuild();

			if (keepUpdated)
			{
				thisStore.addRecordListener(recordListener);
			}
		}

		public void destroy()
		{
			Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "> Enum Destroy called (not implemented)");
		}

		public int getRecordId(int index) throws IllegalArgumentException, RecordStoreNotOpenException
		{
			if (!recordStoreIsOpen) { throw new RecordStoreNotOpenException("Cannot get Record ID of a closed Record Store"); }

			if(index < 0 || index >= count) {throw new IllegalArgumentException("Cannot get Record ID, as the received index is out of bounds"); }

			return elements[index];
		}

		public boolean hasNextElement() { return count > 0 && index < count; }

		public boolean hasPreviousElement() { return index != 0 && count > 0; }

		public boolean isKeptUpdated() { return keepUpdated; }

		public void keepUpdated(boolean keepUpdated)
		{
			if (keepUpdated)
			{
				if (!this.keepUpdated)
				{
					rebuild();
					thisStore.addRecordListener(recordListener);
				}
			}
			else { thisStore.removeRecordListener(recordListener); }

			this.keepUpdated = keepUpdated;
		}

		public byte[] nextRecord() throws InvalidRecordIDException, RecordStoreNotOpenException
		{
			if (!recordStoreIsOpen) { throw new RecordStoreNotOpenException("Cannot get the next record of a closed Record Store"); }
			if(index < 0) { index = 0; }
			if(index >= count) { throw(new InvalidRecordIDException("Next Record ID is out of bounds")); }
			Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "> Enum Next Record " + index);
			return records.get(elements[index++]).clone();
		}

		public int nextRecordId() throws InvalidRecordIDException, RecordStoreNotOpenException
		{
			if (!recordStoreIsOpen) { throw new RecordStoreNotOpenException("Cannot get the next record ID of a closed Record Store"); }
			if(index < 0) { index = 0; }
			if(index >= count) { throw(new InvalidRecordIDException("Next Record ID is out of bounds")); }
			Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "> Enum Next Record ID " + elements[index]);
			return elements[index++];
		}

		public int numRecords()
		{
			Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "> Enum numRecords()");
			return count;
		}

		public byte[] previousRecord() throws InvalidRecordIDException, RecordStoreNotOpenException
		{
			if (!recordStoreIsOpen) { throw new RecordStoreNotOpenException("Cannot get the previous record of a closed Record Store"); }
			if(index == 0 || count == 0) { throw new InvalidRecordIDException("Previous Record is out of bounds"); }

			if(index < 0) { index = records.size(); }

			Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "> Enum Previous Record " + (index-1));

			return records.get(elements[--index]).clone();
		}

		public int previousRecordId() throws InvalidRecordIDException, RecordStoreNotOpenException
		{
			if (!recordStoreIsOpen) { throw new RecordStoreNotOpenException("Cannot get the previous record ID of a closed Record Store"); }
			if(index == 0 || count == 0) { throw new InvalidRecordIDException("Previous Record is out of bounds"); }

			if(index < 0) { index = records.size(); }

			Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "> Enum Previous Record ID " + elements[index-1]);

			return elements[--index];
		}

		public void rebuild()
		{
			reset();
			elements = new int[records.size()];
			count = 0;

			Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": Enumerator > " + (filter == null ? "Not Filtered" : "Filtered") + " Size:" + records.size());

			for (int i = 1; i < records.size(); i++)
			{
				boolean matchesFilter = filter == null || filter.matches(records.get(i));
				// If the tags array is null, return all records, if it exists but has length zero, basically return an empty enumeration (as there are no tags to match), else, match against available tags
				boolean matchesTag = tagsToMatch == null || matchesTag(recordTags.get(i), tagsToMatch);

				if (records.get(i).length > 0 && matchesFilter && matchesTag)
				{
					elements[count++] = recordIds.get(i);
				}
			}

			if(comparator!=null)
			{
				Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "Comparator");
				for (int i = 0; i < count - 1; i++)
				{
					for (int j = 0; j < count - 1 - i; j++)
					{
						if (comparator.compare(records.get(elements[j]), records.get(elements[j + 1])) == RecordComparator.FOLLOWS)
						{
							int temp = elements[j];
							elements[j] = elements[j + 1];
							elements[j + 1] = temp;
						}
					}
				}
			}
		}

		private boolean matchesTag(int recordTag, int[] tags)
		{
			for (int tag : tags)
			{
				if (recordTag == tag) { return true; }
			}
			return false;
		}

		public void reset() { index = -1; }
	}

	/* ************************************************************
				DoJa-specific methods
		*********************************************************** */

	public void setScratchPadIndex(int index) { scratchPadIndex = index; }

	/* ************************************************************
				Saving to and loading from disk
		*********************************************************** */

	public synchronized void saveRecordStore() throws RecordStoreException
	{
		final String ownerVersion = Mobile.isDoJa ? Mobile.getPlatform().loader.getProperty("AppVer") : Mobile.getPlatform().loader.getProperty("MIDlet-Version");
		String recordName = name; // TODO: For doja, get the sp index

		SimpleDateFormat dateFormat = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
		String lastModifiedDate = dateFormat.format(new Date(lastModified));

		int[] validRecords = new int[recordIds.size()-1];

		// Building JSON string with strict RFC 8259 string escaping
		StringBuilder jsonBuilder = new StringBuilder();
		jsonBuilder.append("{\n")
			.append("  \"rmsVersion\": ").append(escapeJsonString(RMS_VERSION)).append(",\n")
			.append("  \"rmsDate\": ").append(escapeJsonString(lastModifiedDate)).append(",\n")
			.append("  \"ownerVersion\": ").append(escapeJsonString(ownerVersion)).append(",\n")
			.append("  \"otherWrite\": ").append(writablebyothers ? 1 : 0).append(",\n")
			.append("  \"lastModified\": ").append(lastModified).append(",\n")
			.append("  \"modificationCount\": ").append(getVersion()).append(",\n")
			.append("  \"authentication\": ").append(authmode).append(",\n")
			.append("  \"ownerVendor\": ").append(escapeJsonString(vendorname)).append(",\n")
			.append("  \"password\": ").append(escapeJsonString(password)).append(",\n")
			.append("  \"recordName\": ").append(escapeJsonString(recordName)).append(",\n")
			.append("  \"baseName\": ").append(escapeJsonString(basename)).append(",\n")
			.append("  \"ownerName\": ").append(escapeJsonString(suitename)).append(",\n")
			.append("  \"compatibleLastId\": ").append(nextid).append(",\n");

		// Write tags, followed by the record IDs
		for(int i = 1; i < recordIds.size(); i++) // Tags
		{
			jsonBuilder.append("  \"tag:").append(recordIds.get(i)).append("\": ").append(recordTags.get(i)).append(",\n");
			validRecords[i-1] = recordIds.get(i);
		}
		jsonBuilder.append("  \"ids\": ").append(Arrays.toString(validRecords)); // IDs

		jsonBuilder.append("\n}"); // JSON has been properly created in memory, now save it to disk

        try {
            storage.commit(jsonBuilder.toString().getBytes("UTF-8"), recordSnapshot());
        } catch (IOException failure) {
            // Keep the shared in-memory instance aligned with the durable store
            // when a mutation did not cross the metadata commit point.
            try {
                records.clear(); recordIds.clear(); recordTags.clear();
                records.add(new byte[0]); recordIds.add(0); recordTags.add(0);
                loadRecordStore(false);
                storage.remember(recordSnapshot());
            } catch (Exception recovery) {
                recordStoreIsOpen = false;
            }
            throw new RecordStoreException("Cannot persist RMS: " + failure);
        }
    }

    private Map<Integer, byte[]> recordSnapshot() {
        Map<Integer, byte[]> snapshot = new HashMap<Integer, byte[]>();
        for (int i = 1; i < recordIds.size(); i++) {
            byte[] data = records.get(i);
            if (data != null) snapshot.put(recordIds.get(i), data);
        }
        return snapshot;
    }

	public void loadRecordStore(boolean createIfNecessary) throws RecordStoreException, RecordStoreNotFoundException, SecurityException
	{
		file = new File(rmsFile);
		if(!file.exists())
		{
			if(!createIfNecessary)
			{
				throw (new RecordStoreNotFoundException("Record Store Doesn't Exist: " +suitename+"/"+basename+".rms"));
			}

			try // Check Record Store File
			{
				Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "> Creating New Record Store "+suitename+"/"+basename+".rms");
				version = 1;
				nextid = Math.max(1, records.size()); // Since "records" always receives a dummy record on start, this will safely be 1 as it should.
				lastModified = System.currentTimeMillis(); // When creating a new empty record, we should save the creation date
				saveRecordStore();
			}
			catch (Exception e)
			{
				Mobile.log(Mobile.LOG_ERROR, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + e.getMessage());
				throw(new RecordStoreException("Problem Opening Record Store (createIfNecessary "+createIfNecessary+"): "+rmsFile));
			}
			return;
		}

		try
		{
			String jsonString = readUtf8File(file.getPath());
			Map<String, Object> jsonMap = parseJsonObject(jsonString);
			if (jsonMap.get("lastModified") instanceof Number) { lastModified = ((Number) jsonMap.get("lastModified")).longValue(); }
			if (jsonMap.get("password") instanceof String) { password = (String) jsonMap.get("password"); }
			if (jsonMap.get("otherWrite") instanceof Number) { writablebyothers = (((Number) jsonMap.get("otherWrite")).intValue() == 1); }
			if (jsonMap.get("authentication") instanceof Number) { authmode = ((Number) jsonMap.get("authentication")).intValue(); }
			if (jsonMap.get("modificationCount") instanceof Number) { version = ((Number) jsonMap.get("modificationCount")).intValue(); }
			if (jsonMap.get("compatibleLastId") instanceof Number) { nextid = ((Number) jsonMap.get("compatibleLastId")).intValue(); }
			int maxId = 0;
			if (jsonMap.get("ids") instanceof List)
			{
				List<?> parsedIds = (List<?>) jsonMap.get("ids");
				for (int i = 0; i < parsedIds.size(); i++)
				{
					int id = ((Number) parsedIds.get(i)).intValue();
					if (id > maxId) { maxId = id; }
					recordIds.add(id);
					Object tagObj = jsonMap.get("tag:" + id);
					recordTags.add(tagObj instanceof Number ? ((Number) tagObj).intValue() : 0);
				}
			}
			if (nextid <= maxId) { nextid = maxId + 1; }
			if (nextid < 1) { nextid = 1; }

			// Throw a security exception if the record is from a different suite and is set to not be accessed by others
			if(!Mobile.getPlatform().loader.suitename.equals(this.suitename) && authmode != AUTHMODE_ANY) { throw new SecurityException("This suite does not have authorization to access the requested RecordStore:" + name); }

			for(int i = 1; i < recordIds.size(); i++) // Read Binary Data
			{
				FileInputStream binfis = new FileInputStream(rmsFile.substring(0, rmsFile.length()-4) + "." + recordIds.get(i));
				byte[] binData = new byte[binfis.available()];
				binfis.read(binData);
				records.add(binData);
				binfis.close();
			}
		}
		catch (Exception e)
		{
			if (nextid < 1) { nextid = Math.max(1, records.size()); }
			Mobile.log(Mobile.LOG_ERROR, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": Couldn't load recordStore:" + name + " :" + e.getMessage());
			e.printStackTrace();
		}
	}

	// The legacy format had no handling of access modes, authorization, etc. For original FreeJ2ME it's even worse, it didn't even save the lastModified date or any recordIDs.
	public void loadLegacyRecordStore(String filePath, boolean createIfNecessary) throws RecordStoreException, RecordStoreNotFoundException
	{
		int offset = 0;
		int reclen;

		FileInputStream fis = null;
		ByteArrayOutputStream bos = null;

		file = new File(filePath);
		try // Read Records
		{
			fis = new FileInputStream(file);
			bos = new ByteArrayOutputStream();

			byte[] buffer = new byte[1024];
			int bytesRead;

			while ((bytesRead = fis.read(buffer)) != -1) { bos.write(buffer, 0, bytesRead); }

			byte[] data = bos.toByteArray();

			if(data.length>=4)
			{
				version = getUInt16(data, offset); offset+=2;
				nextid = getUInt16(data, offset); offset+=2;
				int recordcount = getUInt16(data, offset); offset+=2;

				Mobile.log(Mobile.LOG_DEBUG, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "Record count in "+filePath + ": " + recordcount);

				// get each record's data
				for(int i=0; i<recordcount; i++)
				{
					reclen = getUInt16(data, offset);
					offset+=2;

					loadRecord(data, offset, reclen);
					offset+=reclen;
				}

				if(data.length - offset < 8) // Doesn't have the lastModified field, it's a (very) old, original FreeJ2ME recordStore
				{
					lastModified = System.currentTimeMillis();

					for(int i = 0; i < recordcount; i++)
					{
						recordIds.addElement(i+1);
						recordTags.addElement(0);
					}
				}
				else // Save appears to have lastModified field, so treat it as a FreeJ2ME-Plus legacy recordStore
				{
					// Get last modified date
					lastModified = getLong(data, offset); offset+=8;

					// get record Ids
					if(data.length - offset >= 4) // Good, we already have record ids properly saved, load them up
					{
						for(int i = 0; i < recordcount; i++)
						{
							recordIds.addElement(getUint32(data, offset));
							recordTags.addElement(0);
							offset+=4;
						}
					}
					else // For compatibility with older saves, we'll populate recordIds with the records vector positions (hopefully a new save will correct the data)
					{
						for(int i = 0; i < recordcount; i++)
						{
							recordIds.addElement(i+1);
							recordTags.addElement(0);
						}
					}
				}
			}
			saveRecordStore(); // Save in order to write the converted record on disk
			file.delete(); // Delete this legacy record, as the new one is already in place
		}
		catch (Exception e)
		{
			Mobile.log(Mobile.LOG_ERROR, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + "Problem Reading Record Store: "+filePath);
			Mobile.log(Mobile.LOG_ERROR, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": " + e.getMessage());
			throw(new RecordStoreException("Problem Reading Record Store: "+filePath));
		}
		finally
		{
			try
			{
				if (fis != null) { fis.close(); }
				if (bos != null) { bos.close(); }
			}
			catch (IOException e) { e.printStackTrace(); }
		}
	}


	private static String returnRecordStoreName(String filePath) throws RecordStoreException, RecordStoreNotFoundException, SecurityException
	{
		try
		{
			Map<String, Object> jsonMap = parseJsonObject(readUtf8File(filePath));
			Object recordName = jsonMap.get("recordName");
			if (recordName instanceof String) { return (String) recordName; }
		}
		catch(Exception e) { Mobile.log(Mobile.LOG_ERROR, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": Couldn't return the record Store Name:" + e.getMessage()); }

		Mobile.log(Mobile.LOG_WARNING, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": Record does not have a recordName field. Expect bugs!");
		return null;
	}

	private static String readUtf8File(String filePath) throws IOException
	{
		FileInputStream fis = new FileInputStream(filePath);
		try
		{
			ByteArrayOutputStream bos = new ByteArrayOutputStream();
			byte[] buf = new byte[4096];
			int read;
			while ((read = fis.read(buf)) != -1) { bos.write(buf, 0, read); }
			return new String(bos.toByteArray(), "UTF-8");
		}
		finally { fis.close(); }
	}

	static String escapeJsonString(String value)
	{
		String text = value == null ? "" : value;
		StringBuilder out = new StringBuilder(text.length() + 2);
		out.append('"');
		for (int i = 0; i < text.length(); i++)
		{
			char ch = text.charAt(i);
			switch (ch)
			{
				case '"': out.append("\\\""); break;
				case '\\': out.append("\\\\"); break;
				case '\b': out.append("\\b"); break;
				case '\f': out.append("\\f"); break;
				case '\n': out.append("\\n"); break;
				case '\r': out.append("\\r"); break;
				case '\t': out.append("\\t"); break;
				default:
					if (ch < 0x20)
					{
						final String hex = "0123456789abcdef";
						out.append("\\u00");
						out.append(hex.charAt((ch >> 4) & 0xF));
						out.append(hex.charAt(ch & 0xF));
					}
					else
					{
						out.append(ch);
					}
					break;
			}
		}
		out.append('"');
		return out.toString();
	}

	static Map<String, Object> parseJsonObject(String json)
	{
		if (json == null) { throw new IllegalArgumentException("Null JSON object"); }
		int[] pos = new int[] { 0 };
		Map<String, Object> result = readJsonObject(json, pos);
		skipJsonWs(json, pos);
		if (pos[0] != json.length())
		{
			throw new IllegalArgumentException("Trailing characters after JSON object");
		}
		return result;
	}

	private static Map<String, Object> readJsonObject(String json, int[] pos)
	{
		Map<String, Object> result = new HashMap<String, Object>();
		skipJsonWs(json, pos);
		if (pos[0] >= json.length() || json.charAt(pos[0]) != '{')
		{
			throw new IllegalArgumentException("Expected JSON object");
		}
		pos[0]++;
		skipJsonWs(json, pos);
		if (pos[0] < json.length() && json.charAt(pos[0]) == '}')
		{
			pos[0]++;
			return result;
		}
		while (pos[0] < json.length())
		{
			skipJsonWs(json, pos);
			String key = readJsonString(json, pos);
			skipJsonWs(json, pos);
			if (pos[0] >= json.length() || json.charAt(pos[0]) != ':')
			{
				throw new IllegalArgumentException("Expected ':' after key");
			}
			pos[0]++;
			skipJsonWs(json, pos);
			Object val = readJsonValue(json, pos);
			result.put(key, val);
			skipJsonWs(json, pos);
			if (pos[0] >= json.length())
			{
				throw new IllegalArgumentException("Unterminated JSON object");
			}
			char sep = json.charAt(pos[0]);
			if (sep == ',') { pos[0]++; continue; }
			if (sep == '}') { pos[0]++; return result; }
			throw new IllegalArgumentException("Unexpected char in JSON object: " + sep);
		}
		throw new IllegalArgumentException("Unterminated JSON object");
	}

	private static void skipJsonWs(String s, int[] pos)
	{
		while (pos[0] < s.length())
		{
			char ch = s.charAt(pos[0]);
			if (ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n') { pos[0]++; }
			else { break; }
		}
	}

	private static String readJsonString(String s, int[] pos)
	{
		if (pos[0] >= s.length() || s.charAt(pos[0]) != '"')
		{
			throw new IllegalArgumentException("Expected JSON string");
		}
		pos[0]++;
		StringBuilder sb = new StringBuilder();
		while (pos[0] < s.length())
		{
			char ch = s.charAt(pos[0]++);
			if (ch == '"') { return sb.toString(); }
			if (ch == '\\')
			{
				if (pos[0] >= s.length()) { throw new IllegalArgumentException("Unterminated escape"); }
				char esc = s.charAt(pos[0]++);
				switch (esc)
				{
					case '"': sb.append('"'); break;
					case '\\': sb.append('\\'); break;
					case '/': sb.append('/'); break;
					case 'b': sb.append('\b'); break;
					case 'f': sb.append('\f'); break;
					case 'n': sb.append('\n'); break;
					case 'r': sb.append('\r'); break;
					case 't': sb.append('\t'); break;
					case 'u':
						if (pos[0] + 4 > s.length()) { throw new IllegalArgumentException("Bad unicode escape"); }
						sb.append((char) Integer.parseInt(s.substring(pos[0], pos[0] + 4), 16));
						pos[0] += 4;
						break;
					default:
						sb.append(esc);
						break;
				}
			}
			else { sb.append(ch); }
		}
		throw new IllegalArgumentException("Unterminated JSON string");
	}

	private static Object readJsonValue(String s, int[] pos)
	{
		if (pos[0] >= s.length()) { throw new IllegalArgumentException("Unexpected end of JSON"); }
		char ch = s.charAt(pos[0]);
		if (ch == '"') { return readJsonString(s, pos); }
		if (ch == '{') { return readJsonObject(s, pos); }
		if (ch == '[')
		{
			pos[0]++;
			List<Object> list = new ArrayList<Object>();
			skipJsonWs(s, pos);
			if (pos[0] < s.length() && s.charAt(pos[0]) == ']')
			{
				pos[0]++;
				return list;
			}
			while (pos[0] < s.length())
			{
				skipJsonWs(s, pos);
				list.add(readJsonValue(s, pos));
				skipJsonWs(s, pos);
				if (pos[0] >= s.length())
				{
					throw new IllegalArgumentException("Unterminated JSON array");
				}
				char sep = s.charAt(pos[0]);
				if (sep == ',') { pos[0]++; continue; }
				if (sep == ']') { pos[0]++; return list; }
				throw new IllegalArgumentException("Unexpected char in JSON array: " + sep);
			}
			throw new IllegalArgumentException("Unterminated JSON array");
		}
		int start = pos[0];
		while (pos[0] < s.length())
		{
			char c = s.charAt(pos[0]);
			if (c == ',' || c == '}' || c == ']' || c == ' ' || c == '\t' || c == '\r' || c == '\n') { break; }
			pos[0]++;
		}
		String token = s.substring(start, pos[0]);
		if ("true".equals(token)) { return Boolean.TRUE; }
		if ("false".equals(token)) { return Boolean.FALSE; }
		if ("null".equals(token)) { return null; }
		return Long.valueOf(Long.parseLong(token));
	}

	public final void deleteOutdatedRecords(String rmsPath, String basename)
	{
		File directory = new File(rmsPath);

		if (directory.exists() && directory.isDirectory())
		{
			// Get all files in the directory to then delete any that match the current record's basename
			File[] files = directory.listFiles();

			if (files != null)
			{
				for (File file : files)
				{
					if (file.getName().startsWith(basename)) { file.delete(); }
				}
			}
		}
		else { } // Dir does not exist, nothing to delete
	}


	// These two are used so that FreeJ2ME-Plus matches SquirrelJME's save layout
	public static final String generateBaseName(String owner, String name)
	{
		String base64Encoded = "";

		try
		{
			base64Encoded = Base64Util.encode(name.getBytes("UTF-8"))
				.toLowerCase()
				.replace('=', '_')
				.replace('/', '-');
		}
		catch (Exception e) { Mobile.log(Mobile.LOG_ERROR, RecordStore.class.getPackage().getName() + "." + RecordStore.class.getSimpleName() + ": Failed to properly encode the recordStores disk name!"); }

		return String.format("%08x%02d%s", ownerHashcode(owner, Mobile.getPlatform().loader.suitename), name.length(), base64Encoded);
	}

	public static final int ownerHashcode(String owner, String name) { return name.hashCode() ^ owner.hashCode(); }
}
